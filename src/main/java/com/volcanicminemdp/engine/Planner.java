package com.volcanicminemdp.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Recommends what to do next, by expected Mining XP, without ever accepting a real chance of death.
 *
 * <p>Receding horizon: it scores a set of open-loop plans for the rest of the game (stay, or one or
 * two trips from the player's {@link PlayerModel}, plus how to leave), recommends the best, and
 * runs again as the game moves on, so only a plan's next step is ever acted on.
 *
 * <p>Death is not traded against XP. Dying loses the points (most of a game's XP) and the player's
 * life, so a plan may only stay in the mine while the chance that stability has fallen below a
 * safety floor stays under a small limit, counting the walk out. A plan that would pass the limit
 * gets a leave-by time instead: the latest the player can stop mining and still be out in time.
 * Risky plans therefore pay for their risk in lost mining, never in death. The floor is a margin
 * for what the model does not know (unmodelled events, prior ranges, placeholder timings).
 *
 * <p>Value = in-game XP expected before leaving + 3.8 XP per point (with the XP bonus) times the
 * points held when out: those already held, mining until leaving, flips (50 each while any of the
 * 6 remain) and checks of unchecked vents (50 each).
 *
 * <p>Checks are planned for what they reveal, not just their points. A check plan is a trip with
 * at least one check of an unchecked vent, then a decision: the runs are grouped by what the check
 * would show (in bins of {@link #CHECK_BIN}), and each group gets its own best safe continuation
 * (stay, one more trip, a way out, a leave-by time). The plan is worth the groups' values weighted
 * by how likely each is. Since a mid-stage trip costs the same end-of-game mining whenever it is
 * made, a check from the current stage is planned to start at once.
 *
 * <p>Waiting is planned the same way: keep mining to a coming stability update, then choose by what
 * it shows (the stability then and at the update before, in bins of {@link #STABILITY_BIN}). Without
 * this, a plan that checks nothing is valued as if the player ignored every update to come, which
 * holds it to leaving early in case the vents are bad, and makes checking look better than it is.
 *
 * <p>Known simplifications:
 * <ul>
 * <li>Each plan decides once, after its check or its update; what it does then is scored as if
 * nothing more were learnt. A check plan ignores the updates seen along the way.</li>
 * <li>Each group's continuation is chosen and scored on the same runs, a few hundred per group, so
 * a check plan's value is somewhat optimistic (about 3% for checking two vents at 5:00 in game 2),
 * and a group's choice can be riskier than it looks (held out, 0.9% against a 0.1% limit with 40
 * runs a group). The choices are only there to value the check: once it is seen the planner runs
 * again on the narrowed belief and can always say leave. So what a check plan commits to, and is
 * held to the risk limit on, is getting out safely if the player leaves straight after the check.</li>
 * <li>A continuation is one more trip from the menu, starting after the check's trip ends: a fix
 * made on the spot, right after a check, is not modelled unless the menu has it as one trip.</li>
 * <li>Risk is known only to the end of the current half; toggles after it are decided later and
 * not proposed, and the second half is assumed survivable (the player can always leave).</li>
 * <li>Leaving is timed from the stage the player is on ({@link PlayerModel#exitTicks}); exits
 * that check vents are timed from stage 5's boulder, so from earlier stages they cost the walk
 * there first, which overstates them somewhat.</li>
 * </ul>
 */
public final class Planner
{
	/** Width of the bins check results are grouped by. */
	static final int CHECK_BIN = 5;
	/** Width of the bins stability seen at an update is grouped by. */
	static final int STABILITY_BIN = 4;
	/** In an observation list: the stability, rather than vent 0-2. */
	static final int STABILITY = 3;
	public static final class Settings
	{
		public static final Settings DEFAULT = new Settings(150, 10, 0.001, 10,
			new Risk.Settings(Risk.Settings.DEFAULT.eventProbability, 4_000, 1),
			new Risk.Settings(Risk.Settings.DEFAULT.eventProbability, 16_000, 1));

		final int lookahead;
		final int step;
		final double maxRisk;
		final int safetyFloor;
		final Risk.Settings risk;
		final Risk.Settings checkRisk;

		/**
		 * @param lookahead   how far ahead a mid-stage trip may start
		 * @param step        spacing of mid-stage trip start times
		 * @param maxRisk     the most chance of stability falling below the floor a plan may accept
		 * @param safetyFloor the stability treated as death for {@code maxRisk}; 1 is collapse itself
		 * @param risk        runs used to score every plan
		 * @param checkRisk   runs for check plans, more since they are split by what the check shows
		 */
		public Settings(int lookahead, int step, double maxRisk, int safetyFloor, Risk.Settings risk, Risk.Settings checkRisk)
		{
			if (lookahead < 0 || step < 1 || !(maxRisk >= 0 && maxRisk < 1) || safetyFloor < 1)
			{
				throw new IllegalArgumentException("bad planner settings");
			}
			this.lookahead = lookahead;
			this.step = step;
			this.maxRisk = maxRisk;
			this.safetyFloor = safetyFloor;
			this.risk = risk;
			this.checkRisk = checkRisk;
		}
	}

	/** One scored plan. */
	public static final class Option
	{
		public final Plan plan;
		/** Expected Mining XP from now on. */
		public final double value;
		/**
		 * Chance stability falls below the safety floor before the player is out (or the half ends).
		 * For a check plan: if the player leaves as soon as the check is seen.
		 */
		public final double risk;
		/** Chance of collapse in the same window. */
		public final double collapse;
		/** The last tick of mining before walking out. */
		public final int leave;
		/** Whether the leave time is forced early by risk. */
		public final boolean forced;
		/** Expected points when out. */
		public final double points;
		/** Whether {@code risk} is within the limit. */
		public final boolean safe;
		/**
		 * For a check plan, what to do after the check, by what it shows; empty otherwise. Then
		 * {@link #plan} is only the check's trip, and {@link #leave} the earliest leave-by of any branch.
		 */
		public final List<Branch> branches;
		/** For a check or wait plan, the tick its last observation is seen; -1 otherwise. */
		public final int decideAt;
		/** For a check or wait plan, what is observed (vent 0-2 or {@link #STABILITY}) and when. */
		final int[] observeWhat;
		final int[] observeTicks;

		private Option(Plan plan, double value, double risk, double collapse, int leave, boolean forced, double points,
			boolean safe, List<Branch> branches, int decideAt, int[] observeWhat, int[] observeTicks)
		{
			this.observeWhat = observeWhat;
			this.observeTicks = observeTicks;
			this.plan = plan;
			this.value = value;
			this.risk = risk;
			this.collapse = collapse;
			this.leave = leave;
			this.forced = forced;
			this.points = points;
			this.safe = safe;
			this.branches = branches;
			this.decideAt = decideAt;
		}

		private Option(Plan plan, double value, double risk, double collapse, int leave, boolean forced, double points, boolean safe)
		{
			this(plan, value, risk, collapse, leave, forced, points, safe, Collections.emptyList(), -1, new int[0], new int[0]);
		}

		/** A plan that only keeps mining to an update, then decides. */
		public boolean waits()
		{
			return !branches.isEmpty() && observeWhat[observeWhat.length - 1] == STABILITY;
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
						where.append(i == 0 ? "" : ", ").append(label(observeWhat[i], observeTicks[i])).append(' ')
							.append(sp[i][0]).append('-').append(Math.min(sp[i][1] + bin(observeWhat[i]) - 1, 100));
					}
					out.add(String.format("%.0f%% (%s) %s", 100 * e.getValue()[0], where, e.getKey()));
				});
			return out;
		}

		@Override
		public String toString()
		{
			String head = waits() ? "keep mining to the " + decideAt + " update" : plan.toString();
			String then = branches.isEmpty() ? ""
				: (waits() ? "" : "; seen by " + decideAt) + ", then: " + String.join(" | ", decisions());
			return String.format("%s%s: %.0f XP, %.0f points, P(below floor) %.4f%s%s", head, then, value, points, risk,
				forced ? (branches.isEmpty() ? ", LEAVE BY " : ", sometimes LEAVE BY ") + leave : "", safe ? "" : " UNSAFE");
		}
	}

	/** One group of what is observed (check readings, or stability at updates) and the best way on from it. */
	public static final class Branch
	{
		/** What is observed, in order: vent 0-2 or {@link #STABILITY}. */
		final int[] what;
		final int[] ticks;
		/** The lowest value of each observation's bin. */
		final int[] low;
		public final double probability;
		/** The full plan from now, check included, and its score given this branch. */
		public final Option choice;
		/** The check's trip, left out of {@link #continuation()}; null for a wait. */
		private final Plan.Choice check;

		private Branch(int[] what, int[] ticks, int[] low, double probability, Option choice, Plan.Choice check)
		{
			this.what = what;
			this.ticks = ticks;
			this.low = low;
			this.probability = probability;
			this.choice = choice;
			this.check = check;
		}

		/** What is seen: "B 25-29, C 40-44", or "stability at 550 60-63". */
		public String seen()
		{
			StringBuilder s = new StringBuilder();
			for (int i = 0; i < what.length; i++)
			{
				s.append(i == 0 ? "" : ", ").append(label(what[i], ticks[i])).append(' ').append(low[i])
					.append('-').append(Math.min(low[i] + bin(what[i]) - 1, 100));
			}
			return s.toString();
		}

		/** What is done after the check. */
		public String continuation()
		{
			StringBuilder s = new StringBuilder();
			for (Plan.Choice c : choice.plan.choices())
			{
				if (check == null || c.option != check.option || c.start != check.start)
				{
					s.append(s.length() == 0 ? "" : "; ").append(c);
				}
			}
			return (s.length() == 0 ? "keep mining" : s) + "; " + choice.plan.exit()
				+ (choice.forced ? ", leave early" : "") + (choice.safe ? "" : " UNSAFE");
		}
	}

	public static final class Recommendation
	{
		/** Safe plans best first, then unsafe ones least risky first. */
		public final List<Option> ranked;
		/** Keep mining with no trips and leave at the end (with a forced leave time if needed). */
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
		boolean[] checked = {belief.checked(0), belief.checked(1), belief.checked(2)};
		Ctx c = new Ctx(Risk.draw(belief, s.risk), now, Risk.horizonFor(now), progress, m, checked, s);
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

		List<Plan> singles = new ArrayList<>();
		for (TripOption o : m.trips)
		{
			switch (o.anchor)
			{
				case START:
					if (now == 0)
					{
						singles.add(base.with(o, -1));
					}
					break;
				case AT:
					if (o.stage == progress.stage)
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

		List<Option> options = new ArrayList<>(plans.size());
		Option stay = null;
		for (Plan p : plans)
		{
			Option o = scoreOpen(p, c, -1);
			if (o != null)
			{
				options.add(o);
				if (p == base)
				{
					stay = o;
				}
			}
		}
		Ctx cc = new Ctx(Risk.draw(belief, s.checkRisk), now, c.horizon, progress, m, checked, s);
		for (TripOption o : m.trips)
		{
			Option adaptive = null;
			if (o.anchor == TripOption.Anchor.START && now == 0 || o.anchor == TripOption.Anchor.AFTER && o.stage >= progress.stage)
			{
				adaptive = checkThenDecide(base, o, -1, exits, cc);
			}
			else if (o.anchor == TripOption.Anchor.AT && o.stage == progress.stage)
			{
				adaptive = checkThenDecide(base, o, now + 1 + progress.floatTicks, exits, cc);
			}
			if (adaptive != null)
			{
				options.add(adaptive);
			}
		}
		for (int u = now + 1; u <= Math.min(now + s.lookahead, c.horizon); u++)
		{
			if (MineRules.isUpdateTick(u))
			{
				Option wait = waitThenDecide(base, u, exits, cc);
				if (wait != null)
				{
					options.add(wait);
				}
			}
		}
		Option leaveNow = scoreOpen(base, c, now);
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
		/** Whole-belief outcome distributions by chamber plan: exit variants share them. */
		final Map<String, Dist> cache = new HashMap<>();

		Ctx(Risk.Runs runs, int now, int horizon, Progress progress, PlayerModel m, boolean[] checked, Settings s)
		{
			this.runs = runs;
			this.now = now;
			this.horizon = horizon;
			this.progress = progress;
			this.m = m;
			this.checked = checked;
			this.s = s;
		}

		Risk.Paths paths(Timeline tl, int[] observe)
		{
			return Risk.paths(runs, tl.chamberPlan(progress.chambers), horizon, s.safetyFloor, observe);
		}

		Dist all(Timeline tl)
		{
			StringBuilder key = new StringBuilder();
			for (int[] t : tl.toggles)
			{
				key.append(t[0]).append(':').append(t[1]).append(' ');
			}
			return cache.computeIfAbsent(key.toString(), k -> Dist.of(paths(tl, new int[0]), null, this));
		}
	}

	/**
	 * When runs first fall below the safety floor and when they collapse, cumulative and
	 * conditional on a set of runs (all of them, or one branch of a check).
	 */
	static final class Dist
	{
		final int start;
		final double mass;
		private final double[] belowBy;
		private final double[] collapseBy;

		private Dist(int start, double mass, double[] belowBy, double[] collapseBy)
		{
			this.start = start;
			this.mass = mass;
			this.belowBy = belowBy;
			this.collapseBy = collapseBy;
		}

		/** Over {@code members} of the runs, or all of them if null. */
		static Dist of(Risk.Paths p, int[] members, Ctx c)
		{
			int len = c.horizon - c.now + 1;
			double[] below = new double[len];
			double[] collapse = new double[len];
			double mass = 0;
			int n = members == null ? p.size() : members.length;
			for (int i = 0; i < n; i++)
			{
				int r = members == null ? i : members[i];
				double w = p.weight(r);
				mass += w;
				if (p.below[r] != Risk.Paths.NEVER)
				{
					below[p.below[r] - c.now] += w;
				}
				if (p.collapse[r] != Risk.Paths.NEVER)
				{
					collapse[p.collapse[r] - c.now] += w;
				}
			}
			double b = 0;
			double k = 0;
			for (int t = 0; t < len; t++)
			{
				b += below[t];
				k += collapse[t];
				below[t] = mass > 0 ? b / mass : 0;
				collapse[t] = mass > 0 ? k / mass : 0;
			}
			return new Dist(c.now, mass, below, collapse);
		}

		/** Chance of having been below the floor by the end of tick {@code t}. */
		double below(int t)
		{
			return t < start ? 0 : belowBy[Math.min(t - start, belowBy.length - 1)];
		}

		/** Chance of having collapsed by the end of tick {@code t}. */
		double collapse(int t)
		{
			return t < start ? 0 : collapseBy[Math.min(t - start, collapseBy.length - 1)];
		}
	}

	/**
	 * Scores an open-loop plan, leaving at {@code leaveAt}, or if that is -1 at the natural time
	 * unless risk forces it earlier. Null if the plan cannot be carried out, or has a trip stop past
	 * the horizon: those are decisions for the next half, made when it comes.
	 */
	static Option scoreOpen(Plan p, Ctx c, int leaveAt)
	{
		Timeline tl = leaveAt >= 0 ? new Timeline(c.progress, c.m, p, c.now, leaveAt, c.checked)
			: Timeline.natural(c.progress, c.m, p, c.now, c.checked);
		if (!tl.valid || tl.lastStop > c.horizon)
		{
			return null;
		}
		return score(p, tl, c.all(tl), c, leaveAt >= 0, c.now);
	}

	/**
	 * Scores a plan whose timeline (at its natural or a fixed leave time) is {@code tl}, against an
	 * outcome distribution. Unless the leave time is fixed, it is brought forward to the latest that
	 * keeps the risk within the limit, but not before {@code earliest}.
	 */
	static Option score(Plan p, Timeline tl, Dist d, Ctx c, boolean leaveFixed, int earliest)
	{
		Settings s = c.s;
		Timeline full = tl; // its exit times hold for any earlier leave
		int natural = tl.leave;
		int leave = natural;
		boolean forced = false;
		if (!leaveFixed && d.below(Math.min(natural + full.exitAt(natural), c.horizon)) > s.maxRisk)
		{
			int latest = -1;
			for (int t = Math.min(natural, c.horizon); t >= earliest; t--)
			{
				if (d.below(Math.min(t + full.exitAt(t), c.horizon)) <= s.maxRisk)
				{
					latest = t;
					break;
				}
			}
			leave = latest < 0 ? earliest : latest;
			forced = true;
			tl = new Timeline(c.progress, c.m, p, c.now, leave, c.checked);
			if (!tl.valid)
			{
				return null; // a planned stop would come after the forced leave
			}
		}

		int out = Math.min(leave + full.exitAt(leave), c.horizon);
		double inGame = 0;
		double gained = 0;
		for (int t = c.now + 1; t <= leave; t++)
		{
			inGame += (1 - d.collapse(t - 1)) * tl.xp[t];
			gained += tl.points[t];
		}
		double points = c.progress.points + gained + tl.bonusPoints;
		double survive = 1 - d.collapse(out);
		double value = inGame + Rewards.XP_PER_POINT * c.m.xpMultiplier * survive * points;
		double risk = d.below(out);
		return new Option(p, value, risk, d.collapse(out), leave, forced, points, risk <= s.maxRisk);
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
		Timeline tl0 = Timeline.natural(c.progress, c.m, first, c.now, c.checked);
		if (!tl0.valid || tl0.lastStop > c.horizon)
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
		int afterTrip = trip.anchor == TripOption.Anchor.AT ? start + Timeline.ceil(trip.total) : -1;
		return decideAfter(first, tl0, what, ticks, afterTrip, first.choices().get(0), exits, c);
	}

	/**
	 * Keep mining to the update at {@code update}, then the best way on for each thing it could show:
	 * the stability then, and at the update before if that is still to come. Null if the player
	 * could not stay that long.
	 */
	static Option waitThenDecide(Plan base, int update, List<TripOption> exits, Ctx c)
	{
		Timeline tl0 = Timeline.natural(c.progress, c.m, base, c.now, c.checked);
		if (!tl0.valid || tl0.leave < update)
		{
			return null;
		}
		int before = update - MineRules.UPDATE_PERIOD;
		boolean two = before > c.now;
		int[] what = two ? new int[]{STABILITY, STABILITY} : new int[]{STABILITY};
		int[] ticks = two ? new int[]{before, update} : new int[]{update};
		return decideAfter(base, tl0, what, ticks, -1, null, exits, c);
	}

	/** The bin observation {@code i} of run {@code r} falls in: its lowest value. */
	static int seenBy(Risk.Paths p, int r, int i, int what)
	{
		if (what == STABILITY)
		{
			return Math.floorDiv(Math.min(p.observedStability[i][r], MineRules.MAX_STABILITY), STABILITY_BIN) * STABILITY_BIN;
		}
		return vent(p.observed[i][r], what) / CHECK_BIN * CHECK_BIN;
	}

	private static int bin(int what)
	{
		return what == STABILITY ? STABILITY_BIN : CHECK_BIN;
	}

	private static String label(int what, int tick)
	{
		return what == STABILITY ? "stability at " + tick : String.valueOf("ABC".charAt(what));
	}

	/**
	 * Groups the runs by what is observed at {@code ticks} under {@code first}, and gives each group
	 * its best way on from the last observation: {@code first} as it is, or with one more trip, each
	 * with every way out. Held to the risk limit only on leaving straight after the last
	 * observation, since the planner runs again then. {@code afterTrip}: a tick to also try starting
	 * a trip at (when a check's own trip is back), or -1.
	 */
	private static Option decideAfter(Plan first, Timeline tl0, int[] what, int[] ticks, int afterTrip, Plan.Choice check,
		List<TripOption> exits, Ctx c)
	{
		int decide = ticks[ticks.length - 1];
		Risk.Paths p0 = c.paths(tl0, ticks);
		int runs = p0.size();
		Map<String, List<Integer>> groups = new TreeMap<>();
		Map<String, int[]> lowOf = new HashMap<>();
		for (int r = 0; r < runs; r++)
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

		// The ways on: none, or one more trip decided after the observation, each with every way out.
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
					starts.add(Math.max(decide + 1, afterTrip));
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
		Dist[] dists = new Dist[members.size()];
		for (Plan q : next)
		{
			Timeline tlq = Timeline.natural(c.progress, c.m, q, c.now, c.checked);
			if (!tlq.valid || tlq.lastStop > c.horizon)
			{
				continue;
			}
			Risk.Paths pq = c.paths(tlq, new int[0]);
			for (int b = 0; b < dists.length; b++)
			{
				dists[b] = Dist.of(pq, members.get(b), c);
			}
			List<Plan> variants = new ArrayList<>();
			variants.add(q);
			for (TripOption x : exits)
			{
				variants.add(q.leaving(x));
			}
			for (Plan v : variants)
			{
				Timeline tlv = v == q ? tlq : Timeline.natural(c.progress, c.m, v, c.now, c.checked);
				if (!tlv.valid)
				{
					continue;
				}
				for (int b = 0; b < dists.length; b++)
				{
					Option o = score(v, tlv, dists[b], c, false, decide);
					if (o != null && better(o, best[b]))
					{
						best[b] = o;
					}
				}
			}
		}

		double total = 0;
		for (int[] g : members)
		{
			for (int r : g)
			{
				total += p0.weight(r);
			}
		}
		List<Branch> branches = new ArrayList<>();
		double value = 0;
		double collapse = 0;
		double points = 0;
		int leave = Integer.MAX_VALUE;
		boolean forced = false;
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
			branches.add(new Branch(what, ticks, lows.get(b), pb, o, check));
			value += pb * o.value;
			collapse += pb * o.collapse;
			points += pb * o.points;
			leave = Math.min(leave, o.leave);
			forced |= o.forced;
		}
		if (check == null && branches.stream().map(b -> b.choice.plan + "@" + b.choice.leave).distinct().count() == 1)
		{
			return null; // a wait that changes nothing is just staying
		}
		// Held to the limit on leaving straight after the observation; what follows is re-planned then.
		double prefixRisk = Dist.of(p0, null, c).below(Math.min(decide + tl0.exitAt(decide), c.horizon));
		return new Option(first, value, prefixRisk, collapse, leave, forced, points, prefixRisk <= c.s.maxRisk,
			Collections.unmodifiableList(branches), decide, what, ticks);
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
