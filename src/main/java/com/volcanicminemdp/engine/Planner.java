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

import static com.volcanicminemdp.engine.CheckPlans.*;
import static com.volcanicminemdp.engine.Scoring.*;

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
	static final double[] TRENDS = {0, 1};
	/** Margins searched for each plan's leave rule, above the floor. */
	static final double MARGIN_LOW = -60;
	static final double MARGIN_HIGH = 200;
	static final int MARGIN_STEPS = 8;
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
	static final int[][][][] RESCUE = {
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
	static final double[] RESCUE_ABOVE = {15, 30, 50};
	/**
	 * Rescues are searched only for this many of the best plans that leave early, after every plan
	 * is scored without: they are slow to score and only help plans that would otherwise leave.
	 */
	static final int RESCUE_CANDIDATES = 30;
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

	/** A plan's trips in the order they are made, as timed now (see {@link Timeline#steps}). */
	public static List<Plan.Step> steps(Progress progress, PlayerModel m, Plan plan, int now, boolean[] checked, Settings s)
	{
		return Timeline.steps(progress, m, plan, now, checked, s.xpPerTickSaved);
	}

	/**
	 * The last tick the player can stop mining and still be out, with the exit's margin, on the
	 * plan as timed now (see {@link Timeline#deadline}).
	 */
	public static int deadline(Progress progress, PlayerModel m, Plan plan, int now, boolean[] checked)
	{
		return Timeline.deadline(progress, m, plan, now, checked);
	}

	/** One scored plan. */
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
		/** Chance the rule sets off a check-and-fix trip (a rescue). */
		public double rescued;
		/**
		 * Among runs that leave early: the mean ticks early, and the share that would have gone below
		 * the floor had they stayed (the rest are false alarms the risk limit pays for). NaN if none.
		 */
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

		Option(Plan plan, double value, double risk, double collapse, int leave, double early, double points,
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

		Option(Plan plan, Eval e, boolean safe, LeaveRule rule)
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

		/**
		 * What the player is told to do, without times: the trips by name, the way out, and whether a
		 * decision follows a check. The same plan re-planned a tick later has the same shape.
		 */
		public String shape()
		{
			StringBuilder b = new StringBuilder();
			for (Plan.Choice c : plan.choices())
			{
				b.append(c.option.name).append("; ");
			}
			return b.append(plan.exit().name).append(branches.isEmpty() ? "" : "; decide").toString();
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

		Branch(int[] what, int[] low, double probability, Option choice, Plan.Choice check)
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

		/**
		 * The plan to advise: the one advised before ({@code previous}, a {@link Option#shape}, or
		 * null) while it is safe and within {@link #MARGIN} of the best; else staying, under the same
		 * test; else the best. Advice that changes between updates for a few XP, or a trip worth a
		 * few XP over mining on, costs the player more in reading and walking than it gains, and
		 * differences that small are within the planner's sampling noise and trip-time error.
		 */
		public Option choose(String previous)
		{
			Option best = best();
			if (!best.safe)
			{
				return best;
			}
			if (previous != null)
			{
				for (Option o : ranked)
				{
					if (o.safe && o.value >= best.value - MARGIN && o.shape().equals(previous))
					{
						return o;
					}
				}
			}
			return stay.safe && stay.value >= best.value - MARGIN ? stay : best;
		}

		/** XP within which plans count as equal for advice: about 1% of a game. */
		public static final double MARGIN = 150;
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
		// boulder yet, and where they are on the walk is not known: trips out from it set off once
		// every opening they could be on is over. (Not offering them until the first chip left a
		// game that turned bad on the walk only "leave now": at 9:23 left in the user's game of
		// 2026-12-11T23:32Z, with a safe fix of A and B on offer twenty ticks later.)
		int reach = now + 1;
		for (TripOption o : m.trips)
		{
			if (o.anchor == TripOption.Anchor.START && startable(o, now, progress))
			{
				reach = Math.max(reach, Timeline.ceil(o.total));
			}
		}
		int firstOut = reach;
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
					if (o.stage == progress.stage)
					{
						for (int t = firstOut; t <= firstOut + s.lookahead - 1; t += s.step)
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
			if (o.anchor == TripOption.Anchor.AT && o.stage == progress.stage)
			{
				return checkThenDecide(base, o, Math.max(firstOut, now + 1 + progress.floatTicks), exits, cc);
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



	static void addIfPossible(List<Plan> next, Plan first, TripOption o, int start)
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

}
