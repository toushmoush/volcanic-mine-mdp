package com.volcanicminemdp.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * Recommends what to do next, by expected Mining XP, without ever accepting a real chance of death.
 *
 * <p>Receding horizon: it scores a set of plans for the rest of the game (stay, or one or two trips
 * from the player's {@link PlayerModel}, plus how to leave), recommends the best, and runs again as
 * the game moves on, so only a plan's next step is ever acted on.
 *
 * <p>A plan's trips are fixed when it is made. Its leaving is not: every plan carries a
 * {@link LeaveRule}, which at each stability update projects stability over the time it would take
 * to get out if the player stayed, from the latest change and how that change is moving, and
 * leaves if the projection comes too close to the floor. So a plan reacts to what the updates show,
 * as the player would. Each plan's rule is made as bold as its simulated runs allow within the risk
 * limit. The rule sees only what the player sees; the real player, with the filter's full belief,
 * can only do better, so a plan's value is a lower bound.
 *
 * <p>Death is not traded against XP. Dying loses the points (most of a game's XP) and the player's
 * life, so a plan may only be used if the chance that stability falls below a safety floor before
 * the player is out stays under a small limit. The floor is a margin for what the model does not
 * know (unmodelled events, prior ranges, placeholder timings).
 *
 * <p>Value = in-game XP expected before leaving + 3.8 XP per point (with the XP bonus) times the
 * points held when out: those already held, mining until leaving, flips (50 each while any of the
 * 6 remain) and checks of unchecked vents (50 each).
 *
 * <p>Checks are planned for what they reveal, not just their points. A check plan is a trip with
 * at least one check of an unchecked vent, then a decision: the runs are grouped by what the check
 * would show (in bins of {@link #CHECK_BIN}), and each group gets its own best safe continuation
 * (stay, one more trip, a way out, each with its own leave rule). The plan is worth the groups'
 * values weighted by how likely each is. Since a mid-stage trip costs the same end-of-game mining
 * whenever it is made, a check from the current stage is planned to start at once.
 *
 * <p>Known simplifications:
 * <ul>
 * <li>The leave rule sees only stability; what checks reveal is used only by check plans, and each
 * check plan decides once. Trips themselves never react to updates.</li>
 * <li>A check plan's continuations are chosen and scored on the same runs, a few hundred per group,
 * so its value is somewhat optimistic, and a group's choice can be riskier than it looks. Once the
 * check is seen the planner runs again on the narrowed belief and can always say leave, so what a
 * check plan is held to the risk limit on is getting out safely if the player leaves straight
 * after the check.</li>
 * <li>After an early leave, the plan's later toggles still shape the runs until the player is out.</li>
 * <li>In the first half, plans are scored to the 5:00 re-roll and then take the second half's
 * value from a precomputed table ({@link SecondHalf}) at the stability each run reaches and the
 * boulder and flips the plan has by then. Without a table for the player model, the second half
 * is assumed survivable and its mining counted as planned.</li>
 * <li>Leaving is timed from the stage the player is on ({@link PlayerModel#exitTicks}); exits
 * that check vents are timed from stage 5's boulder, so from earlier stages they cost the walk
 * there first, which overstates them somewhat.</li>
 * </ul>
 */
public final class Planner
{
	/** Width of the bins check results are grouped by. */
	static final int CHECK_BIN = 5;
	/** Weights tried on how the change is moving (0: assume the latest change holds). */
	private static final double[] TRENDS = {0, 1};
	/** Margins searched for each plan's leave rule, above the floor. */
	private static final double MARGIN_LOW = -60;
	private static final double MARGIN_HIGH = 200;
	private static final int MARGIN_STEPS = 8;
	/**
	 * A rescue: when the rule fires, check B and C if they are not known this half, and set the
	 * ones that need it to drive their vents towards 50 (A is left as it is: the user's way once
	 * the game is past stage 2), then go back to mining. Timings by [stage 4 or later][B and C
	 * known][mask: 1 B changes, 2 C changes] = {ticks of mining lost, B fixed at +, C fixed at +}.
	 * Measured in game 6 (stage 3: north B +39, C +54, chamber B +68, chamber C +106, back +121;
	 * stage 4: +27, +43, +61, +91, back +112), with "check and fix only B" and the fix-only trips
	 * built from its legs (stage 4's spot is beside chamber B; chamber B to C about 31, C to stage 3
	 * 14 and to stage 4 21). Stages 1-2 take stage 3's timings and stage 5 stage 4's: not measured.
	 */
	private static final int[][][][] RESCUE = {
		{ // stages 1-3
			{{81, 0, 0}, {85, 68, 0}, {114, 0, 99}, {121, 68, 106}}, // checking B and C first
			{{0, 0, 0}, {25, 12, 0}, {55, 0, 41}, {58, 12, 41}}, // already known
		},
		{ // stages 4-5
			{{63, 0, 0}, {65, 61, 0}, {112, 0, 91}, {112, 61, 91}},
			{{0, 0, 0}, {6, 4, 0}, {57, 0, 36}, {60, 4, 36}},
		},
	};

	static int[][] rescueTiming(int stage, boolean known)
	{
		return RESCUE[stage >= 4 ? 1 : 0][known ? 1 : 0];
	}
	/** How far above the leave margin a rescue may be set off: each is searched. */
	private static final double[] RESCUE_ABOVE = {15, 30, 50};
	/**
	 * Rescues are searched only for this many of the best plans that leave early, after every plan
	 * is scored without: they are slow to score and only help plans that would otherwise leave.
	 */
	private static final int RESCUE_CANDIDATES = 30;
	/** How sure the filter must be which side of 50 an unchecked vent is on to change its chamber. */
	static final double SURE = 0.9;

	/**
	 * Whether the player may still be on a start trip: nothing mined yet, and the trip not over.
	 * Advice in play begins a tick or more after the start, during the opening walk, so start trips
	 * stay on offer until the first chip; until then the player is not at the boulder.
	 */
	static boolean startable(TripOption o, int now, Progress p)
	{
		return p.stage == 1 && p.hitsLeft == Rewards.STAGE_HITS[0] && now < Timeline.ceil(o.total);
	}

	public static final class Settings
	{
		public static final Settings DEFAULT = new Settings(150, 10, 0.01, 5, 11,
			new Risk.Settings(Risk.Settings.DEFAULT.eventProbability, 4_000, 1),
			new Risk.Settings(Risk.Settings.DEFAULT.eventProbability, 16_000, 1));

		final int lookahead;
		final int step;
		final double maxRisk;
		public final int safetyFloor;
		final double xpPerTickSaved;
		final Risk.Settings risk;
		final Risk.Settings checkRisk;

		/**
		 * @param lookahead   how far ahead a mid-stage trip may start
		 * @param step        spacing of mid-stage trip start times
		 * @param maxRisk     the most chance of stability falling below the floor a plan may accept
		 * @param safetyFloor the stability treated as death for {@code maxRisk}; 1 is collapse itself
		 * @param xpPerTickSaved what a tick out before 0:30 is worth, in XP: the next game starts that
		 *                    much sooner. The aim is XP per hour, so this is the user's rate over a
		 *                    whole cycle: about 12,000 XP a game in 950 ticks plus a minute between
		 *                    games (the user), about 11. Zero would maximise XP per game.
		 * @param risk        runs used to score every plan
		 * @param checkRisk   runs for check plans, more since they are split by what the check shows
		 */
		public Settings(int lookahead, int step, double maxRisk, int safetyFloor, double xpPerTickSaved,
			Risk.Settings risk, Risk.Settings checkRisk)
		{
			if (lookahead < 0 || step < 1 || !(maxRisk >= 0 && maxRisk < 1) || safetyFloor < 1 || !(xpPerTickSaved >= 0))
			{
				throw new IllegalArgumentException("bad planner settings");
			}
			this.lookahead = lookahead;
			this.step = step;
			this.maxRisk = maxRisk;
			this.safetyFloor = safetyFloor;
			this.xpPerTickSaved = xpPerTickSaved;
			this.risk = risk;
			this.checkRisk = checkRisk;
		}

		/** The same, scoring plans on {@code runs} runs and check plans on {@code checkRuns}. */
		public Settings withRuns(int runs, int checkRuns)
		{
			return new Settings(lookahead, step, maxRisk, safetyFloor, xpPerTickSaved,
				new Risk.Settings(risk.eventProbability, runs, risk.seed),
				new Risk.Settings(checkRisk.eventProbability, checkRuns, checkRisk.seed));
		}
	}

	/**
	 * When to leave early. At a stability update the player could leave from (not mid-trip), project
	 * stability over the updates that would come before they could be out if they stayed: each next
	 * change is the latest change plus {@code trend} times how much it moved at this update, per
	 * update ahead, kept within what the formula allows. Leave if the lowest projected stability is
	 * under the floor plus {@code margin}.
	 */
	public static final class LeaveRule
	{
		/** Never leave early: stay to the plan's natural leave. */
		public static final LeaveRule NEVER = new LeaveRule(Double.NEGATIVE_INFINITY, 0);

		public final double margin;
		public final double trend;
		/**
		 * Before leaving: the first time the projection is under the floor plus this (but not under
		 * the floor plus {@code margin}), check every vent and fix every chamber, if there is mining
		 * left after it. A fix takes a while to turn stability round, so this has to fire earlier
		 * than leaving would. Negative infinity: never.
		 */
		public final double rescueMargin;

		public LeaveRule(double margin, double trend)
		{
			this(margin, trend, Double.NEGATIVE_INFINITY);
		}

		public LeaveRule(double margin, double trend, double rescueMargin)
		{
			this.margin = margin;
			this.trend = trend;
			this.rescueMargin = rescueMargin;
		}

		boolean rescues()
		{
			return rescueMargin > margin;
		}

		/**
		 * The lowest stability projected over {@code updates} updates, from {@code s} after a change
		 * of {@code change} that moved by {@code moved} since the update before.
		 */
		double project(int s, int change, int moved, int updates)
		{
			double low = s;
			double level = s;
			for (int j = 1; j <= updates; j++)
			{
				double next = Math.max(-25, Math.min(23, change + j * trend * moved));
				level += next;
				low = Math.min(low, level);
			}
			return low;
		}

		@Override
		public String toString()
		{
			return margin == Double.NEGATIVE_INFINITY ? "never early"
				: String.format("%sleave when projected within %.0f of the floor%s",
				rescues() ? String.format("check and fix when projected within %.0f, ", rescueMargin) : "",
				margin, trend == 0 ? "" : ", with the trend");
		}
	}

	/** One scored plan. */
	/** A plan's trips in the order they are made, as timed now. */
	public static List<Plan.Choice> inOrder(Progress progress, PlayerModel m, Plan plan, int now, boolean[] checked, Settings s)
	{
		return Timeline.inOrder(progress, m, plan, now, checked, s.xpPerTickSaved);
	}

	public static final class Option
	{
		public final Plan plan;
		/** Expected Mining XP from now on, plus time saved for the next game at the cycle XP rate. */
		public final double value;
		/**
		 * Chance stability falls below the safety floor before the player is out (or the half ends).
		 * For a check plan: if the player leaves as soon as the check is seen.
		 */
		public final double risk;
		/** Chance of collapse in the same window. */
		public final double collapse;
		/** The earliest tick any run stops mining to walk out. */
		public final int leave;
		/** Chance the leave rule ends the game early. */
		public final double early;
		/** Whether the plan ever leaves early. */
		public final boolean forced;
		/**
		 * Among runs that leave early: the mean ticks early, and the share that would have gone below
		 * the floor had they stayed (the rest are false alarms the risk limit pays for). NaN if none.
		 */
		/** Chance the rule sets off a check-and-fix trip (a rescue). */
		public double rescued;
		public double earlyBy = Double.NaN;
		public double earlyNeeded = Double.NaN;
		/** Expected points when out. */
		public final double points;
		/** Whether {@code risk} is within the limit. */
		public final boolean safe;
		/** How this plan leaves early; for a check plan, each branch has its own. */
		public final LeaveRule rule;
		/**
		 * For a check plan, what to do after the check, by what it shows; empty otherwise. Then
		 * {@link #plan} is only the check's trip.
		 */
		public final List<Branch> branches;
		/** For a check plan, the tick its last check is seen; -1 otherwise. */
		public final int decideAt;
		/** For a check plan, the vents checked and when, in order. */
		final int[] observeWhat;
		final int[] observeTicks;

		private Option(Plan plan, double value, double risk, double collapse, int leave, double early, double points,
			boolean safe, LeaveRule rule, List<Branch> branches, int decideAt, int[] observeWhat, int[] observeTicks)
		{
			this.plan = plan;
			this.value = value;
			this.risk = risk;
			this.collapse = collapse;
			this.leave = leave;
			this.early = early;
			this.forced = early > 0;
			this.points = points;
			this.safe = safe;
			this.rule = rule;
			this.branches = branches;
			this.decideAt = decideAt;
			this.observeWhat = observeWhat;
			this.observeTicks = observeTicks;
		}

		private Option(Plan plan, Eval e, boolean safe, LeaveRule rule)
		{
			this(plan, e.value, e.risk, e.collapse, e.leave, e.early, e.points, safe, rule,
				Collections.emptyList(), -1, new int[0], new int[0]);
			this.earlyBy = e.early > 0 ? e.earlyBy : Double.NaN;
			this.earlyNeeded = e.early > 0 ? e.earlyNeeded : Double.NaN;
			this.rescued = e.rescued;
		}

		/**
		 * The branches grouped by what is done in them, most likely first: the chance, what is done,
		 * and the span of each checked vent's readings that lead to it (not every reading in a span
		 * need lead there).
		 */
		public List<String> decisions()
		{
			Map<String, double[]> p = new LinkedHashMap<>();
			Map<String, int[][]> span = new HashMap<>();
			for (Branch b : branches)
			{
				String what = b.continuation();
				p.computeIfAbsent(what, k -> new double[1])[0] += b.probability;
				int[][] sp = span.computeIfAbsent(what, k -> new int[b.low.length][]);
				for (int i = 0; i < b.low.length; i++)
				{
					sp[i] = sp[i] == null ? new int[]{b.low[i], b.low[i]}
						: new int[]{Math.min(sp[i][0], b.low[i]), Math.max(sp[i][1], b.low[i])};
				}
			}
			List<String> out = new ArrayList<>();
			p.entrySet().stream()
				.sorted((x, y) -> Double.compare(y.getValue()[0], x.getValue()[0]))
				.forEach(e ->
				{
					int[][] sp = span.get(e.getKey());
					StringBuilder where = new StringBuilder();
					for (int i = 0; i < sp.length; i++)
					{
						where.append(i == 0 ? "" : ", ").append("ABC".charAt(observeWhat[i])).append(' ')
							.append(sp[i][0]).append('-').append(Math.min(sp[i][1] + CHECK_BIN - 1, 100));
					}
					out.add(String.format("%.0f%% (%s) %s", 100 * e.getValue()[0], where, e.getKey()));
				});
			return out;
		}

		@Override
		public String toString()
		{
			String then = branches.isEmpty() ? ""
				: "; seen by " + decideAt + ", then: " + String.join(" | ", decisions());
			String leaving = branches.isEmpty() && (early > 0 || rescued > 0)
				? String.format(", %sleaves early in %.0f%% (%s)",
				rescued > 0 ? String.format("checks and fixes in %.0f%%, ", 100 * rescued) : "", 100 * early, rule) : "";
			return String.format("%s%s: %.0f XP, %.0f points, P(below floor) %.4f%s%s", plan, then, value, points, risk,
				leaving, safe ? "" : " UNSAFE");
		}
	}

	/** One group of check results and the best way on from it. */
	public static final class Branch
	{
		/** The vents checked, in the order seen. */
		final int[] what;
		/** The lowest reading of each checked vent's bin. */
		final int[] low;
		public final double probability;
		/** The full plan from now, check included, and its score given this branch. */
		public final Option choice;
		private final Plan.Choice check;

		private Branch(int[] what, int[] low, double probability, Option choice, Plan.Choice check)
		{
			this.what = what;
			this.low = low;
			this.probability = probability;
			this.choice = choice;
			this.check = check;
		}

		/** What the check shows: "B 25-29, C 40-44". */
		public String seen()
		{
			StringBuilder s = new StringBuilder();
			for (int i = 0; i < what.length; i++)
			{
				s.append(i == 0 ? "" : ", ").append("ABC".charAt(what[i])).append(' ').append(low[i])
					.append('-').append(Math.min(low[i] + CHECK_BIN - 1, 100));
			}
			return s.toString();
		}

		/** What is done after the check. */
		public String continuation()
		{
			StringBuilder s = new StringBuilder();
			for (Plan.Choice c : choice.plan.choices())
			{
				if (c.option != check.option || c.start != check.start)
				{
					s.append(s.length() == 0 ? "" : "; ").append(c);
				}
			}
			return (s.length() == 0 ? "keep mining" : s) + "; " + choice.plan.exit()
				+ (choice.forced ? ", may leave early" : "") + (choice.safe ? "" : " UNSAFE");
		}
	}

	public static final class Recommendation
	{
		/** Safe plans best first, then unsafe ones least risky first. */
		public final List<Option> ranked;
		/** Keep mining with no trips, leaving by its rule. */
		public final Option stay;
		/** Walk out now. */
		public final Option leaveNow;

		private Recommendation(List<Option> ranked, Option stay, Option leaveNow)
		{
			this.ranked = ranked;
			this.stay = stay;
			this.leaveNow = leaveNow;
		}

		public Option best()
		{
			return ranked.get(0);
		}
	}

	private Planner()
	{
	}

	public static Recommendation plan(VentFilter belief, Progress progress, PlayerModel m, Settings s)
	{
		int now = belief.elapsed();
		Ctx c = Ctx.of(belief, s.risk, progress, m, s);
		Plan base = Plan.stay(m.fastestExit());
		List<TripOption> exits = new ArrayList<>();
		if (now >= MineRules.REROLL_TICK)
		{
			// Leaving past the vents can earn check points; only the second half's exit is planned.
			for (TripOption o : m.trips)
			{
				if (o.anchor == TripOption.Anchor.EXIT && o != base.exit())
				{
					exits.add(o);
				}
			}
		}

		// On the opening walk (nothing mined, a start trip not yet over) the player is not at the
		// boulder, so trips out from it are not on offer yet.
		boolean opening = m.trips.stream().anyMatch(o -> o.anchor == TripOption.Anchor.START && startable(o, now, progress));
		List<Plan> singles = new ArrayList<>();
		for (TripOption o : m.trips)
		{
			switch (o.anchor)
			{
				case START:
					if (startable(o, now, progress))
					{
						singles.add(base.with(o, -1));
					}
					break;
				case AT:
					if (o.stage == progress.stage && !opening)
					{
						for (int t = now + 1; t <= now + s.lookahead; t += s.step)
						{
							singles.add(base.with(o, t));
						}
					}
					break;
				case AFTER:
					if (o.stage >= progress.stage)
					{
						singles.add(base.with(o, -1));
					}
					break;
				default:
					break;
			}
		}
		List<Plan> plans = new ArrayList<>(singles);
		for (int i = 0; i < singles.size(); i++)
		{
			for (int j = i + 1; j < singles.size(); j++)
			{
				Plan a = singles.get(i);
				Plan b = singles.get(j);
				boolean bothAt = a.choices().get(0).option.anchor == TripOption.Anchor.AT
					&& b.choices().get(0).option.anchor == TripOption.Anchor.AT;
				if (bothAt)
				{
					continue; // two returns from one stage: rarely sensible, and many
				}
				try
				{
					plans.add(a.with(b.choices().get(0).option, b.choices().get(0).start));
				}
				catch (IllegalArgumentException sameMoment)
				{
					// two trips for one stage change
				}
			}
		}
		plans.add(0, base);
		int n = plans.size();
		for (TripOption o : exits)
		{
			for (int i = 0; i < n; i++)
			{
				plans.add(plans.get(i).leaving(o));
			}
		}

		// Plans are scored independently, so in parallel; the order of the results is kept.
		List<Option> scored = plans.parallelStream().map(p -> scorePlan(p, c, false)).collect(Collectors.toList());
		List<Integer> leaving = new ArrayList<>();
		for (int i = 0; i < scored.size(); i++)
		{
			Option o = scored.get(i);
			if (o != null && o.early > 0)
			{
				leaving.add(i);
			}
		}
		leaving.sort(Comparator.comparing((Integer i) -> !scored.get(i).safe).thenComparingDouble(i -> -scored.get(i).value));
		List<Integer> again = leaving.subList(0, Math.min(RESCUE_CANDIDATES, leaving.size()));
		List<Option> rescued = again.parallelStream().map(i -> scorePlan(plans.get(i), c, true)).collect(Collectors.toList());
		for (int k = 0; k < again.size(); k++)
		{
			scored.set(again.get(k), rescued.get(k));
		}
		List<Option> options = new ArrayList<>(plans.size());
		Option stay = scored.get(0); // the base plan, first
		for (Option o : scored)
		{
			if (o != null)
			{
				options.add(o);
			}
		}
		Ctx cc = Ctx.of(belief, s.checkRisk, progress, m, s);
		m.trips.parallelStream().map(o ->
		{
			if (o.anchor == TripOption.Anchor.START && startable(o, now, progress)
				|| o.anchor == TripOption.Anchor.AFTER && o.stage >= progress.stage)
			{
				return checkThenDecide(base, o, -1, exits, cc);
			}
			if (o.anchor == TripOption.Anchor.AT && o.stage == progress.stage && !opening)
			{
				return checkThenDecide(base, o, now + 1 + progress.floatTicks, exits, cc);
			}
			return null;
		}).collect(Collectors.toList()).stream().filter(Objects::nonNull).forEach(options::add);
		Option leaveNow = leaveAt(base, c, now);
		options.add(leaveNow);
		options.sort(Comparator.comparing((Option o) -> !o.safe)
			.thenComparingDouble(o -> o.safe ? -o.value : o.risk));
		return new Recommendation(options, stay, leaveNow);
	}

	/** Everything a scoring needs that does not change between plans. */
	static final class Ctx
	{
		final Risk.Runs runs;
		final int now;
		final int horizon;
		final Progress progress;
		final PlayerModel m;
		final boolean[] checked;
		final Settings s;
		/** The update ticks after now, to the horizon: where the leave rule looks. */
		final int[] updates;
		/** Stability now, and the change at the latest update. */
		final int stability;
		final int change;
		/**
		 * Vents the player can judge now without checking: checked, or the filter is at least
		 * {@link #SURE} sure which side of 50 they are on. Only these, and vents checked by the plan
		 * first, may have their chamber changed.
		 */
		final boolean[] sure = new boolean[3];
		/** The second half's value, for first-half plans; null in the second half or without a table. */
		final SecondHalf second;
		/** Runs under each chamber plan, observed at every update: exit variants and branches share them. */
		private final Map<String, Risk.Paths> cache = new ConcurrentHashMap<>();

		Ctx(Risk.Runs runs, int now, int horizon, Progress progress, PlayerModel m, boolean[] checked, Settings s,
			int stability, int change, SecondHalf second)
		{
			this.second = second;
			this.runs = runs;
			this.now = now;
			this.horizon = horizon;
			this.progress = progress;
			this.m = m;
			this.checked = checked;
			this.s = s;
			this.stability = stability;
			this.change = change;
			int n = 0;
			int[] u = new int[MineRules.GAME_TICKS / MineRules.UPDATE_PERIOD + 1];
			for (int t = now + 1; t <= horizon; t++)
			{
				if (MineRules.isUpdateTick(t))
				{
					u[n++] = t;
				}
			}
			this.updates = Arrays.copyOf(u, n);
		}

		static Ctx of(VentFilter belief, Risk.Settings runs, Progress progress, PlayerModel m, Settings s)
		{
			int now = belief.elapsed();
			boolean[] checked = {belief.checked(0), belief.checked(1), belief.checked(2)};
			Ctx c = new Ctx(Risk.draw(belief, runs), now, Risk.horizonFor(now), progress, m, checked, s,
				belief.stability(), belief.lastChange(), now < MineRules.REROLL_TICK ? SecondHalf.of(m) : null);
			for (int v = 0; v < 3; v++)
			{
				double[] p = belief.marginal(v);
				double below = 0;
				double above = 0;
				for (int x = 0; x < p.length; x++)
				{
					below += x < 50 ? p[x] : 0;
					above += x > 50 ? p[x] : 0;
				}
				c.sure[v] = checked[v] || below >= SURE || above >= SURE;
			}
			return c;
		}

		Risk.Paths paths(Timeline tl, int[] observe)
		{
			return Risk.paths(runs, tl.chamberPlan(progress.chambers), horizon, s.safetyFloor, observe);
		}

		/** The runs under a timeline's chamber changes, observed at every update. */
		Risk.Paths atUpdates(Timeline tl)
		{
			StringBuilder key = new StringBuilder();
			for (int[] t : tl.toggles)
			{
				key.append(t[0]).append(':').append(t[1]).append(t[2] != 0 ? "?" : "").append(' ');
			}
			return cache.computeIfAbsent(key.toString(),
				k -> Risk.paths(runs, tl.chamberPlan(progress.chambers), horizon, s.safetyFloor, updates, false));
		}
	}

	/** Expected outcomes of one way of leaving, over a set of runs. */
	/** A run after a rescue set off at tick {@code at}: when it falls below the floor and collapses. */
	private static final class Rescue
	{
		final int at;
		final int below;
		final int collapse;
		/** Flips the rescue made that still pay. */
		final int flips;
		/** Stability after each of the context's updates. */
		final byte[] stability;

		/** Ticks of mining lost, and the tick of the last fix. */
		final int lost;
		final int fixedBy;

		Rescue(int at, int below, int collapse, int flips, byte[] stability, int lost, int fixedBy)
		{
			this.at = at;
			this.below = below;
			this.collapse = collapse;
			this.flips = flips;
			this.stability = stability;
			this.lost = lost;
			this.fixedBy = fixedBy;
		}
	}

	private static final class Eval
	{
		double value;
		double risk;
		double collapse;
		double early;
		/** Among runs leaving early: ticks early, and whether staying would have gone below the floor. */
		double earlyBy;
		double earlyNeeded;
		double rescued;
		double points;
		int leave = Integer.MAX_VALUE;
	}

	/**
	 * A plan's runs and what leaving at each of its decision points would be worth, ready to score
	 * any leave rule against.
	 */
	private static final class Scorer
	{
		private final Timeline tl;
		private final Risk.Paths paths;
		private final int[] members;
		private final Ctx c;
		private final double[] cumXp;
		private final double[] cumPoints;
		/** Points from mining alone, for the mining a left-out fix gives back. */
		private final double[] cumMined;
		/** The ticks the rule may leave at, ascending, before the natural leave. */
		private final int[] decide;
		/** {@code projected[trend][k][j]}: the rule's projection at decision k for member j, less the floor. */
		private final float[][][] projected;
		/** Whether runs still in at 5:00 go on into the second half (index of the 5:00 update), or -1. */
		private final int carryAt;
		private final double hitsAtReroll;
		private final int flipsAtReroll;
		/** For rescues: the plan's chambers, each decision's index in {@code c.updates}, and their outcomes. */
		private final ChamberPlan chambers;
		private final int[] decideUpdate;
		private final Rescue[][] rescues;
		/** At each decision: the rescue's timings, and whether there is time for it before the natural leave. */
		private final int[][][] timing;
		private final boolean[] rescuable;

		Scorer(Timeline tl, Risk.Paths paths, int[] members, Ctx c, int earliest)
		{
			this.tl = tl;
			this.paths = paths;
			this.members = members;
			this.c = c;
			int last = tl.leave;
			int u = c.updates.length - 1;
			carryAt = c.second != null && tl.leave > MineRules.REROLL_TICK && u >= 0
				&& c.updates[u] == MineRules.REROLL_TICK ? u : -1;
			hitsAtReroll = SecondHalf.hitsDone(tl.stageAt(MineRules.REROLL_TICK), tl.hitsLeft[Math.min(MineRules.REROLL_TICK, last)]);
			flipsAtReroll = c.progress.flipsUsed + tl.togglesBy(MineRules.REROLL_TICK);
			cumXp = new double[last + 1];
			cumPoints = new double[last + 1];
			cumMined = new double[last + 1];
			for (int t = c.now + 1; t <= last; t++)
			{
				cumXp[t] = cumXp[t - 1] + tl.xp[t];
				cumPoints[t] = cumPoints[t - 1] + tl.points[t] + tl.bonus[t];
				cumMined[t] = cumMined[t - 1] + tl.points[t];
			}

			List<Integer> at = new ArrayList<>();
			for (int i = 0; i < c.updates.length; i++)
			{
				int d = c.updates[i];
				if (d > earliest && d < tl.leave && !tl.inTrip[d] && d + tl.exitAt(d) <= MineRules.GAME_TICKS - 1)
				{
					at.add(i);
				}
			}
			decide = new int[at.size()];
			decideUpdate = new int[at.size()];
			for (int k = 0; k < decide.length; k++)
			{
				decide[k] = c.updates[at.get(k)];
				decideUpdate[k] = at.get(k);
			}
			chambers = tl.chamberPlan(c.progress.chambers);
			rescues = new Rescue[decide.length][];
			timing = new int[decide.length][][];
			rescuable = new boolean[decide.length];
			for (int k = 0; k < decide.length; k++)
			{
				int d = decide[k];
				timing[k] = rescueTiming(tl.stageAt(d), tl.known(1, d) && tl.known(2, d));
				rescuable[k] = d + timing[k][3][0] < tl.leave;
			}
			int n = size();
			projected = new float[TRENDS.length][decide.length][n];
			LeaveRule[] rules = new LeaveRule[TRENDS.length];
			for (int x = 0; x < TRENDS.length; x++)
			{
				rules[x] = new LeaveRule(0, TRENDS[x]);
			}
			int floor = c.s.safetyFloor;
			for (int j = 0; j < n && decide.length > 0; j++)
			{
				int r = run(j);
				int prev = c.stability;
				int change = c.change;
				int k = 0;
				for (int i = 0; i < c.updates.length && k < decide.length; i++)
				{
					int seen = paths.observedStability[i][r];
					int latest = seen - prev;
					// The change before the re-roll says nothing about how the new vents will move.
					boolean firstAfterReroll = c.updates[i] - MineRules.UPDATE_PERIOD == MineRules.REROLL_TICK;
					int moved = firstAfterReroll ? 0 : latest - change;
					prev = seen;
					change = latest;
					if (at.get(k) == i)
					{
						int d = decide[k];
						int out = Math.min(d + MineRules.UPDATE_PERIOD + tl.exitAt(d), c.horizon);
						int ahead = Math.max(0, (Math.min(out, MineRules.LAST_UPDATE_TICK) - d) / MineRules.UPDATE_PERIOD);
						for (int x = 0; x < TRENDS.length; x++)
						{
							projected[x][k][j] = (float) (rules[x].project(seen, latest, moved, ahead) - floor);
						}
						k++;
					}
				}
			}
		}

		int size()
		{
			return members == null ? paths.size() : members.length;
		}

		int run(int j)
		{
			return members == null ? j : members[j];
		}

		/** Outcomes when every run leaves at {@code leave}. */
		Eval fixed(int leave)
		{
			Eval e = new Eval();
			double mass = 0;
			for (int j = 0; j < size(); j++)
			{
				int r = run(j);
				double w = paths.weight(r);
				mass += w;
				add(e, r, w, leave, null);
			}
			return finish(e, mass);
		}

		/** Outcomes under a leave rule (trend index {@code x}), with or without a rescue first. */
		Eval rule(double margin, int x)
		{
			return rule(margin, x, Double.NEGATIVE_INFINITY);
		}

		Eval rule(double margin, int x, double rescueMargin)
		{
			Eval e = new Eval();
			double mass = 0;
			int floor = c.s.safetyFloor;
			for (int j = 0; j < size(); j++)
			{
				int r = run(j);
				double w = paths.weight(r);
				mass += w;
				int leave = tl.leave;
				Rescue saved = null;
				int k = 0;
				for (; k < decide.length; k++)
				{
					if (projected[x][k][j] < margin)
					{
						leave = decide[k];
						break;
					}
					if (projected[x][k][j] < rescueMargin && rescuable[k])
					{
						saved = rescue(k, j);
						break;
					}
				}
				if (saved != null)
				{
					// The same rule on the rescued run, at every update from then on: the trip passes
					// the stairs, so the player can give up on it and leave.
					e.rescued += w;
					int prev = c.stability;
					int change = c.change;
					int next = k + 1;
					for (int i = 0; i < c.updates.length && next < decide.length; i++)
					{
						int seen = saved.stability[i];
						int latest = seen - prev;
						boolean firstAfterReroll = c.updates[i] - MineRules.UPDATE_PERIOD == MineRules.REROLL_TICK;
						int moved = firstAfterReroll ? 0 : latest - change;
						prev = seen;
						change = latest;
						if (decideUpdate[next] != i)
						{
							continue;
						}
						int d = decide[next++];
						if (projection(x, d, seen, latest, moved) - floor < margin)
						{
							leave = d;
							break;
						}
					}
				}
				if (leave < tl.leave)
				{
					e.early += w;
					e.earlyBy += w * (tl.leave - leave);
					int stayedOut = Math.min(tl.leave + tl.exitAt(tl.leave), c.horizon);
					e.earlyNeeded += (saved != null ? saved.below : paths.below[r]) <= stayedOut ? w : 0;
				}
				add(e, r, w, leave, saved);
			}
			return finish(e, mass);
		}

		private double projection(int x, int d, int seen, int latest, int moved)
		{
			int out = Math.min(d + MineRules.UPDATE_PERIOD + tl.exitAt(d), c.horizon);
			int ahead = Math.max(0, (Math.min(out, MineRules.LAST_UPDATE_TICK) - d) / MineRules.UPDATE_PERIOD);
			return new LeaveRule(0, TRENDS[x]).project(seen, latest, moved, ahead);
		}

		/** Run j rescued at decision k, computed once. */
		private Rescue rescue(int k, int j)
		{
			if (rescues[k] == null)
			{
				rescues[k] = new Rescue[size()];
			}
			Rescue res = rescues[k][j];
			if (res == null)
			{
				byte[] st = new byte[c.updates.length];
				int[] o = Risk.rescue(c.runs, run(j), chambers, decide[k], timing[k], c.horizon, c.s.safetyFloor, c.updates, st);
				int flipsLeft = Math.max(0, Rewards.MAX_FLIPS - c.progress.flipsUsed - tl.togglesBy(Math.min(o[4], tl.leave)));
				int flips = Math.min(Integer.bitCount(o[2]), flipsLeft);
				res = new Rescue(decide[k], o[0], o[1], flips, st, o[3], o[4]);
				rescues[k][j] = res;
			}
			return res;
		}

		/** The tick whose mining has been done by {@code t}, after a rescue's lost ticks. */
		private static int mined(int t, Rescue saved)
		{
			return saved == null || t <= saved.at ? t : Math.max(saved.at, t - saved.lost);
		}

		private void add(Eval e, int r, double w, int leave, Rescue saved)
		{
			if (carryAt >= 0 && leave == tl.leave)
			{
				carry(e, r, w, saved);
				return;
			}
			int out = Math.min(leave + tl.exitAt(leave), c.horizon);
			int collapsedAt = saved != null ? saved.collapse : paths.collapse[r];
			int belowAt = saved != null ? saved.below : paths.below[r];
			boolean dead = belowAt <= out;
			boolean gone = collapsedAt <= out;
			int minedTo = Math.max(c.now, mined(Math.min(leave, collapsedAt), saved));
			double xp = cumXp[minedTo] + back(cumXp, r, minedTo);
			boolean fixed = saved != null && leave >= saved.fixedBy;
			double points = c.progress.points + cumPoints[mined(leave, saved)] + tl.exitBonus
				+ (fixed ? Rewards.FLIP_POINTS * saved.flips : 0) - Rewards.FLIP_POINTS * unneeded(r, leave)
				+ back(cumMined, r, mined(leave, saved));
			double rate = Rewards.XP_PER_POINT * c.m.xpMultiplier;
			// Time saved counts to the real exit, not one capped at the horizon: past the last update
			// a sooner finish still starts the next game sooner (game 11).
			e.value += w * (xp + (gone ? 0 : rate * points) + timeSaved(gone ? Math.min(out, collapsedAt) : leave + tl.exitAt(leave)));
			e.points += w * points;
			e.risk += dead ? w : 0;
			e.collapse += gone ? w : 0;
			e.leave = Math.min(e.leave, leave);
		}

		/**
		 * Out (or dead) at {@code out}: the next game starts that much before the end of this one,
		 * and those ticks are worth the cycle's XP rate. (Counted to 0:30 at first, which made a
		 * finish after it worth nothing over one at the last moment.)
		 */
		private double timeSaved(int out)
		{
			return c.s.xpPerTickSaved * Math.max(0, MineRules.GAME_TICKS - out);
		}

		/** Flips the plan counted on that run {@code r} did not make by {@code t}: fixes it did not need. */
		private int unneeded(int r, int t)
		{
			return paths.skipped == null ? 0 : Math.min(Integer.bitCount(paths.skipped[r]), tl.paidFixesIfNeededBy(t));
		}

		/**
		 * The mining run {@code r} gets back by tick {@code t} from fixes it left out: everything after
		 * them happens that much sooner, so by {@code t} it has mined about what the plan mines in its
		 * last ticks before {@code t} once more.
		 */
		private double back(double[] cum, int r, int t)
		{
			if (paths.skipped == null || paths.skipped[r] == 0)
			{
				return 0;
			}
			int g = tl.savedBy(paths.skipped[r], t);
			return g == 0 ? 0 : cum[t] - cum[Math.max(c.now, t - g)];
		}

		/**
		 * A run still in at 5:00: the first half as planned, then the second half's value from the
		 * table (time saved included, as the table's plans are scored the same way).
		 */
		private void carry(Eval e, int r, double w, Rescue saved)
		{
			int t = MineRules.REROLL_TICK;
			int collapsedAt = saved != null ? saved.collapse : paths.collapse[r];
			int belowAt = saved != null ? saved.below : paths.below[r];
			boolean dead = belowAt <= t;
			boolean gone = collapsedAt <= t;
			int done = mined(t, saved);
			int minedTo = Math.max(c.now, mined(Math.min(t, collapsedAt), saved));
			double xp = cumXp[minedTo] + back(cumXp, r, minedTo);
			double held = c.progress.points + cumPoints[done] + (saved != null ? Rewards.FLIP_POINTS * saved.flips : 0)
				- Rewards.FLIP_POINTS * unneeded(r, t) + back(cumMined, r, done);
			double rate = Rewards.XP_PER_POINT * c.m.xpMultiplier;
			int seen = saved != null ? saved.stability[carryAt] : paths.observedStability[carryAt][r];
			double hits = saved != null ? SecondHalf.hitsDone(tl.stageAt(done), tl.hitsLeft[done]) : hitsAtReroll;
			int flips = flipsAtReroll + (saved != null ? saved.flips : 0) - unneeded(r, t);
			double[] after = gone ? new double[2] : c.second.at(seen, hits, flips);
			e.value += w * (xp + (gone ? 0 : rate * held + after[0]));
			e.points += w * (held + after[1]);
			e.risk += dead ? w : 0;
			e.collapse += gone ? w : 0;
			e.leave = Math.min(e.leave, tl.leave);
		}

		private static Eval finish(Eval e, double mass)
		{
			if (mass > 0)
			{
				e.value /= mass;
				e.points /= mass;
				e.risk /= mass;
				e.collapse /= mass;
				e.rescued /= mass;
				if (e.early > 0)
				{
					e.earlyBy /= e.early;
					e.earlyNeeded /= e.early;
				}
				e.early /= mass;
			}
			return e;
		}

		/** The boldest rule within the risk limit, and its outcomes; the least risky one if none is. */
		/** As below, searching rescues too if {@code rescue}. */
		Object[] best(boolean rescue)
		{
			double max = c.s.maxRisk;
			Eval never = rule(Double.NEGATIVE_INFINITY, 0);
			if (never.risk <= max || decide.length == 0)
			{
				return new Object[]{LeaveRule.NEVER, never};
			}
			Eval best = null;
			LeaveRule bestRule = null;
			Eval safest = null;
			LeaveRule safestRule = null;
			for (int y = 0; y < TRENDS.length * (1 + (rescue ? RESCUE_ABOVE.length : 0)); y++)
			{
				int x = y % TRENDS.length;
				int z = y / TRENDS.length - 1;
				double above = z < 0 ? Double.NEGATIVE_INFINITY : RESCUE_ABOVE[z];
				Eval high = rule(MARGIN_HIGH, x, MARGIN_HIGH + above);
				if (safest == null || high.risk < safest.risk)
				{
					safest = high;
					safestRule = new LeaveRule(MARGIN_HIGH, TRENDS[x], MARGIN_HIGH + above);
				}
				if (high.risk > max)
				{
					continue;
				}
				double lo = MARGIN_LOW;
				double hi = MARGIN_HIGH;
				Eval atHi = high;
				Eval atLo = rule(lo, x, lo + above);
				if (atLo.risk <= max)
				{
					hi = lo;
					atHi = atLo;
				}
				else
				{
					for (int i = 0; i < MARGIN_STEPS; i++)
					{
						double mid = (lo + hi) / 2;
						Eval e = rule(mid, x, mid + above);
						if (e.risk <= max)
						{
							hi = mid;
							atHi = e;
						}
						else
						{
							lo = mid;
						}
					}
				}
				if (best == null || atHi.value > best.value)
				{
					best = atHi;
					bestRule = new LeaveRule(hi, TRENDS[x], hi + above);
				}
			}
			return best != null ? new Object[]{bestRule, best} : new Object[]{safestRule, safest};
		}

		/** Where in {@code TRENDS} a rule's trend is. */
		static int trendIndex(LeaveRule rule)
		{
			for (int x = 0; x < TRENDS.length; x++)
			{
				if (TRENDS[x] == rule.trend)
				{
					return x;
				}
			}
			throw new IllegalArgumentException("trend " + rule.trend + " is not one the planner uses");
		}
	}

	/** A plan at its natural timeline with its boldest safe leave rule; null if it cannot be made. */
	static Option scorePlan(Plan p, Ctx c)
	{
		return scorePlan(p, c, false);
	}

	/** As above; {@code rescue}: its leave rule may check and fix before leaving. */
	static Option scorePlan(Plan p, Ctx c, boolean rescue)
	{
		Timeline tl = Timeline.natural(c.progress, c.m, p, c.now, c.checked, c.s.xpPerTickSaved);
		if (!tl.valid || tl.lastStop > c.horizon || tl.blindChange(c.sure))
		{
			return null;
		}
		return closed(p, tl, c.atUpdates(tl), null, c, c.now, rescue);
	}

	/**
	 * Scores a plan over {@code members} of the runs (all if null), choosing its leave rule; the
	 * rule may leave only at updates after {@code earliest}.
	 */
	static Option closed(Plan p, Timeline tl, Risk.Paths paths, int[] members, Ctx c, int earliest)
	{
		return closed(p, tl, paths, members, c, earliest, false);
	}

	static Option closed(Plan p, Timeline tl, Risk.Paths paths, int[] members, Ctx c, int earliest, boolean rescue)
	{
		Object[] b = new Scorer(tl, paths, members, c, earliest).best(rescue);
		Eval e = (Eval) b[1];
		return new Option(p, e, e.risk <= c.s.maxRisk, (LeaveRule) b[0]);
	}

	/** Scores a plan under a given leave rule, as chosen elsewhere: to test a choice on fresh runs. */
	static Option underRule(Plan p, Timeline tl, Risk.Paths paths, int[] members, Ctx c, int earliest, LeaveRule rule)
	{
		Scorer sc = new Scorer(tl, paths, members, c, earliest);
		Eval e = rule == LeaveRule.NEVER ? sc.rule(Double.NEGATIVE_INFINITY, 0)
			: sc.rule(rule.margin, Scorer.trendIndex(rule), rule.rescueMargin);
		return new Option(p, e, e.risk <= c.s.maxRisk, rule);
	}

	/** Walking out at {@code leave}; null if that cannot be done. */
	static Option leaveAt(Plan p, Ctx c, int leave)
	{
		Timeline tl = new Timeline(c.progress, c.m, p, c.now, leave, c.checked);
		if (!tl.valid)
		{
			return null;
		}
		Eval e = new Scorer(tl, c.atUpdates(tl), null, c, Integer.MAX_VALUE).fixed(leave);
		return new Option(p, e, e.risk <= c.s.maxRisk, LeaveRule.NEVER);
	}

	/** Safe beats unsafe; then more value if safe, less risk if not. */
	private static boolean better(Option a, Option b)
	{
		if (b == null)
		{
			return true;
		}
		if (a.safe != b.safe)
		{
			return a.safe;
		}
		if (a.safe)
		{
			return a.value > b.value;
		}
		return a.risk < b.risk || a.risk == b.risk && a.value > b.value;
	}

	/**
	 * A trip that checks at least one unchecked vent, then the best way on for each thing the
	 * checks could show. Null if the trip checks nothing new this half or cannot be made.
	 */
	static Option checkThenDecide(Plan base, TripOption trip, int start, List<TripOption> exits, Ctx c)
	{
		Plan first;
		try
		{
			first = base.with(trip, start);
		}
		catch (IllegalArgumentException e)
		{
			return null;
		}
		Timeline tl0 = Timeline.natural(c.progress, c.m, first, c.now, c.checked, c.s.xpPerTickSaved);
		if (!tl0.valid || tl0.lastStop > c.horizon || tl0.blindChange(c.sure))
		{
			return null;
		}
		int leftAt;
		switch (trip.anchor)
		{
			case AT:
				leftAt = start;
				break;
			case AFTER:
				leftAt = tl0.stageDone[trip.stage];
				break;
			default:
				leftAt = c.now;
				break;
		}
		// The checks that tell something new: unchecked vents, seen within the risk horizon.
		List<int[]> looks = new ArrayList<>();
		boolean[] seen = new boolean[3];
		for (int i = 0; i < trip.stops(); i++)
		{
			int v = trip.targets[i];
			int tick = leftAt + Timeline.ceil(trip.offsets[i]);
			if (trip.kinds[i] == TripOption.Kind.CHECK && !c.checked[v] && !seen[v] && tick <= c.horizon)
			{
				seen[v] = true;
				looks.add(new int[]{tick, v});
			}
		}
		if (looks.isEmpty())
		{
			return null;
		}
		looks.sort(Comparator.comparingInt(l -> l[0]));
		int[] ticks = new int[looks.size()];
		int[] what = new int[looks.size()];
		for (int i = 0; i < ticks.length; i++)
		{
			ticks[i] = looks.get(i)[0];
			what[i] = looks.get(i)[1];
		}
		int decide = ticks[ticks.length - 1];

		// Group the runs by what the checks show.
		Risk.Paths p0 = c.paths(tl0, ticks);
		Map<String, List<Integer>> groups = new TreeMap<>();
		Map<String, int[]> lowOf = new HashMap<>();
		for (int r = 0; r < p0.size(); r++)
		{
			int[] low = new int[ticks.length];
			for (int i = 0; i < ticks.length; i++)
			{
				low[i] = seenBy(p0, r, i, what[i]);
			}
			String key = Arrays.toString(low);
			groups.computeIfAbsent(key, k -> new ArrayList<>()).add(r);
			lowOf.putIfAbsent(key, low);
		}
		List<int[]> members = new ArrayList<>();
		List<int[]> lows = new ArrayList<>();
		for (Map.Entry<String, List<Integer>> g : groups.entrySet())
		{
			members.add(g.getValue().stream().mapToInt(Integer::intValue).toArray());
			lows.add(lowOf.get(g.getKey()));
		}

		// The ways on: none, or one more trip decided after the check, each with every way out.
		// When the player is back at the boulder after the check trip: a fix decided on what it showed
		// goes from there (a check on a stage change can end well past the usual lookahead).
		int afterTrip;
		switch (trip.anchor)
		{
			case AT:
				afterTrip = start + Timeline.ceil(trip.total);
				break;
			case AFTER:
				afterTrip = tl0.stageDone[trip.stage] + Timeline.ceil(trip.total);
				break;
			default:
				afterTrip = -1;
				break;
		}
		List<Plan> next = new ArrayList<>();
		next.add(first);
		for (TripOption o : c.m.trips)
		{
			if (o.anchor == TripOption.Anchor.AT && o.stage >= c.progress.stage)
			{
				TreeSet<Integer> starts = new TreeSet<>();
				for (int t = decide + 1; t <= Math.max(c.now + c.s.lookahead, decide + 1); t += 2 * c.s.step)
				{
					starts.add(t);
				}
				if (afterTrip >= 0)
				{
					for (int k = 0; k < 3; k++)
					{
						starts.add(Math.max(decide + 1, afterTrip + 1) + 2 * k * c.s.step);
					}
				}
				for (int t : starts)
				{
					addIfPossible(next, first, o, t);
				}
			}
			else if (o.anchor == TripOption.Anchor.AFTER && o.stage >= c.progress.stage
				&& tl0.stageDone[o.stage] >= decide)
			{
				addIfPossible(next, first, o, -1);
			}
		}

		Option[] best = new Option[members.size()];
		for (Plan q : next)
		{
			Timeline tlq = Timeline.natural(c.progress, c.m, q, c.now, c.checked, c.s.xpPerTickSaved);
			if (!tlq.valid || tlq.lastStop > c.horizon)
			{
				continue;
			}
			Risk.Paths pq = c.atUpdates(tlq);
			List<Plan> variants = new ArrayList<>();
			variants.add(q);
			for (TripOption x : exits)
			{
				variants.add(q.leaving(x));
			}
			for (Plan v : variants)
			{
				Timeline tlv = v == q ? tlq : Timeline.natural(c.progress, c.m, v, c.now, c.checked, c.s.xpPerTickSaved);
				if (!tlv.valid || tlv.blindChange(c.sure))
				{
					continue;
				}
				for (int b = 0; b < best.length; b++)
				{
					Option o = closed(v, tlv, pq, members.get(b), c, decide);
					if (better(o, best[b]))
					{
						best[b] = o;
					}
				}
			}
		}

		// Each branch's choice, re-scored with fixes before leaving: after the check the vents it saw
		// are known, so a rescue no longer has to check first. Only the chosen way on is re-scored,
		// so this costs one rescue search a branch (searching every way on took 10-13 s a plan).
		for (int b = 0; b < best.length; b++)
		{
			if (best[b] != null)
			{
				Timeline tlb = Timeline.natural(c.progress, c.m, best[b].plan, c.now, c.checked, c.s.xpPerTickSaved);
				Option o = closed(best[b].plan, tlb, c.atUpdates(tlb), members.get(b), c, decide, true);
				if (better(o, best[b]))
				{
					best[b] = o;
				}
			}
		}

		double total = 0;
		for (int r = 0; r < p0.size(); r++)
		{
			total += p0.weight(r);
		}
		Plan.Choice check = first.choices().get(0);
		List<Branch> branches = new ArrayList<>();
		double value = 0;
		double collapse = 0;
		double points = 0;
		double early = 0;
		int leave = Integer.MAX_VALUE;
		for (int b = 0; b < best.length; b++)
		{
			if (best[b] == null)
			{
				return null; // no way on at all in this branch
			}
			double w = 0;
			for (int r : members.get(b))
			{
				w += p0.weight(r);
			}
			double pb = w / total;
			Option o = best[b];
			branches.add(new Branch(what, lows.get(b), pb, o, check));
			value += pb * o.value;
			collapse += pb * o.collapse;
			points += pb * o.points;
			early += pb * o.early;
			leave = Math.min(leave, o.leave);
		}
		// Held to the limit on leaving straight after the check; what follows is re-planned then.
		int out = Math.min(decide + tl0.exitAt(decide), c.horizon);
		double prefixRisk = 0;
		for (int r = 0; r < p0.size(); r++)
		{
			prefixRisk += p0.below[r] <= out ? p0.weight(r) : 0;
		}
		prefixRisk /= total;
		return new Option(first, value, prefixRisk, collapse, leave, early, points, prefixRisk <= c.s.maxRisk,
			LeaveRule.NEVER, Collections.unmodifiableList(branches), decide, what, ticks);
	}

	/** The bin a check of vent {@code what} (observation {@code i}) of run {@code r} falls in: its lowest value. */
	static int seenBy(Risk.Paths p, int r, int i, int what)
	{
		return vent(p.observed[i][r], what) / CHECK_BIN * CHECK_BIN;
	}

	private static void addIfPossible(List<Plan> next, Plan first, TripOption o, int start)
	{
		try
		{
			next.add(first.with(o, start));
		}
		catch (IllegalArgumentException sameMoment)
		{
			// the check's own stage change
		}
	}

	private static int vent(int packed, int v)
	{
		return v == 0 ? Simulator.ventA(packed) : v == 1 ? Simulator.ventB(packed) : Simulator.ventC(packed);
	}
}
