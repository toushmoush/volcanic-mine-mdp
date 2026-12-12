package com.volcanicminemdp.engine;

import java.util.SplittableRandom;

/**
 * How likely the mine is to collapse, or stability to fall below a threshold, between now and a
 * horizon: the filter's belief over the vents, run forward with the {@link Simulator} under a plan
 * of chamber changes.
 *
 * <p>Future events (each cancelling a tick's move and update) branch the stability path in ways
 * that do not merge, so they are sampled rather than enumerated. When the belief holds few enough
 * vent combinations, each is run with its own weight and several event draws; otherwise
 * combinations are drawn by weight. The draws are made once per belief, as {@link Runs}, so that
 * every plan scored against them sees identical vents and events: differences between plans are
 * then never sampling noise. The seed is fixed, so the same belief always gives the same draws.
 *
 * <p>The horizon cannot pass the 5:00 re-roll, which forgets the vents, or the last update. What
 * happens after the re-roll depends on the player's later checks and fixes; that is the planner's
 * concern, not this one's.
 */
public final class Risk
{
	/** Assumptions for the forward runs. */
	public static final class Settings
	{
		/**
		 * Two games had 9 events in 78 cycle ticks that carried a move or an update. Unlike the
		 * filter's silent-event setting, this counts earthquakes too: ahead of time, either is possible.
		 */
		public static final Settings DEFAULT = new Settings(9.0 / 78, 20_000, 1);

		final double eventProbability;
		final int simulations;
		final long seed;
		/**
		 * Lava beasts as {@link Simulator#step(MineState, boolean)} assumes (none at the first
		 * update, one alive at every later one) instead of drawn by {@link MineRules#noBeastChance}:
		 * for comparing runs with plain stepping.
		 */
		final boolean usualBeasts;

		/**
		 * @param eventProbability chance of an event on each cycle tick with a move or an update
		 * @param simulations      forward runs per evaluation (more when every combination is run)
		 * @param seed             fixes the random draws
		 */
		public Settings(double eventProbability, int simulations, long seed)
		{
			this(eventProbability, simulations, seed, false);
		}

		public Settings(double eventProbability, int simulations, long seed, boolean usualBeasts)
		{
			if (!(eventProbability >= 0 && eventProbability <= 1))
			{
				throw new IllegalArgumentException("probability out of range: " + eventProbability);
			}
			if (simulations < 1)
			{
				throw new IllegalArgumentException("simulations must be positive");
			}
			this.eventProbability = eventProbability;
			this.simulations = simulations;
			this.seed = seed;
			this.usualBeasts = usualBeasts;
		}
	}

	/**
	 * The forward runs for one belief: a starting vent combination, a weight and a fixed draw of
	 * future events for each, up to the end of the current half.
	 */
	public static final class Runs
	{
		private final int start;
		private final int stability;
		private final int[] vents;
		private final double[] weight;
		/** Bit i set: an event fires on {@code eventTicks[i]}. */
		private final long[] events;
		private final int[] eventTicks;
		/** Bit k set: no lava beast is alive at the update on tick 25k ({@link MineRules#NO_BEAST_BONUS}). */
		private final long[] noBeast;

		private Runs(int start, int stability, int[] vents, double[] weight, long[] events, int[] eventTicks, long[] noBeast)
		{
			this.start = start;
			this.stability = stability;
			this.vents = vents;
			this.weight = weight;
			this.events = events;
			this.eventTicks = eventTicks;
			this.noBeast = noBeast;
		}

		/** Whether run {@code r} has no lava beast alive at the update on {@code tick}. */
		boolean noBeast(int r, int tick)
		{
			return (noBeast[r] >>> (tick / MineRules.UPDATE_PERIOD) & 1) != 0;
		}

		/** The tick the belief was taken at. */
		public int start()
		{
			return start;
		}

		public int size()
		{
			return vents.length;
		}
	}

	/** The outcome distribution from one evaluation. */
	public static final class Result
	{
		private final int start;
		private final int horizon;
		/** Probability that the lowest stability reached is i; index 0 means collapse. */
		private final double[] lowest;
		/** Probability of collapsing on each tick. */
		private final double[] collapseAt;
		/** Probability of first falling below the floor on each tick. */
		private final double[] belowAt;
		private final int floor;
		private final int runs;

		private Result(int start, int horizon, double[] lowest, double[] collapseAt, double[] belowAt, int floor, int runs)
		{
			this.start = start;
			this.horizon = horizon;
			this.lowest = lowest;
			this.collapseAt = collapseAt;
			this.belowAt = belowAt;
			this.floor = floor;
			this.runs = runs;
		}

		/**
		 * Probability that stability has fallen below the floor given to {@link #evaluate(Runs,
		 * ChamberPlan, int, int)} by the end of tick {@code elapsed}, counting the current value.
		 */
		public double belowFloorBy(int elapsed)
		{
			double p = belowAt[start];
			for (int t = start + 1; t <= Math.min(elapsed, horizon); t++)
			{
				p += belowAt[t];
			}
			return p;
		}

		/** Probability of first falling below the floor on tick {@code elapsed} (the start tick: already below). */
		public double belowFloorAt(int elapsed)
		{
			return elapsed >= start && elapsed <= horizon ? belowAt[elapsed] : 0;
		}

		public int floor()
		{
			return floor;
		}

		/** Probability that stability reaches 0 or less by the horizon. */
		public double collapse()
		{
			return lowest[0];
		}

		/**
		 * Probability that stability is below {@code threshold} at some point by the horizon,
		 * counting the current value.
		 */
		public double below(int threshold)
		{
			double p = 0;
			for (int s = 0; s < Math.min(threshold, lowest.length); s++)
			{
				p += lowest[s];
			}
			return p;
		}

		/** Probability of collapse by the end of tick {@code elapsed}. */
		public double collapseBy(int elapsed)
		{
			double p = 0;
			for (int t = start + 1; t <= Math.min(elapsed, horizon); t++)
			{
				p += collapseAt[t];
			}
			return p;
		}

		/** Probability of collapse on exactly tick {@code elapsed}. */
		public double collapseAt(int elapsed)
		{
			return elapsed > start && elapsed <= horizon ? collapseAt[elapsed] : 0;
		}

		public int start()
		{
			return start;
		}

		public int horizon()
		{
			return horizon;
		}

		/** Forward runs simulated. */
		public int runs()
		{
			return runs;
		}
	}

	private Risk()
	{
	}

	/** The furthest horizon from {@code elapsed}: the 5:00 update, or the last update of the game. */
	public static int horizonFor(int elapsed)
	{
		return elapsed < MineRules.REROLL_TICK ? MineRules.REROLL_TICK : MineRules.LAST_UPDATE_TICK;
	}

	/** Risk to the end of the current half, with the chambers left as they are. */
	public static Result evaluate(VentFilter belief, int chambers)
	{
		return evaluate(belief, ChamberPlan.constant(chambers), horizonFor(belief.elapsed()), Settings.DEFAULT);
	}

	public static Result evaluate(VentFilter belief, ChamberPlan plan, int horizon, Settings settings)
	{
		return evaluate(draw(belief, settings), plan, horizon);
	}

	/** Draws the runs for a belief, to score any number of plans against. */
	public static Runs draw(VentFilter belief, Settings settings)
	{
		int start = belief.elapsed();
		int end = horizonFor(start);
		int[] eventTicks = new int[64];
		int e = 0;
		for (int t = start + 1; t <= end; t++)
		{
			if (MineRules.isEventTick(t) && (MineRules.isMoveTick(t) || MineRules.isUpdateTick(t)))
			{
				eventTicks[e++] = t;
			}
		}
		eventTicks = java.util.Arrays.copyOf(eventTicks, e);

		int count = belief.candidates();
		int[] packed = new int[count];
		double[] weight = new double[count];
		int[] k = {0};
		belief.forEach((a, b, c, p) ->
		{
			packed[k[0]] = a << 16 | b << 8 | c;
			weight[k[0]] = p;
			k[0]++;
		});

		double pEvent = settings.eventProbability;
		boolean random = pEvent > 0 && pEvent < 1 || !settings.usualBeasts;
		SplittableRandom rng = new SplittableRandom(settings.seed);
		int[] vents;
		double[] w;
		if (count <= settings.simulations)
		{
			int copies = random ? Math.max(1, settings.simulations / count) : 1;
			vents = new int[count * copies];
			w = new double[count * copies];
			for (int i = 0, j = 0; i < count; i++)
			{
				for (int r = 0; r < copies; r++, j++)
				{
					vents[j] = packed[i];
					w[j] = weight[i] / copies;
				}
			}
		}
		else
		{
			// Systematic resampling: draw d is the combination where the cumulative weight passes (u + d) / N.
			int draws = settings.simulations;
			vents = new int[draws];
			w = new double[draws];
			double step = 1.0 / draws;
			double next = rng.nextDouble() * step;
			double cumulative = 0;
			int i = 0;
			for (int d = 0; d < draws; d++)
			{
				while (i < count - 1 && cumulative + weight[i] <= next)
				{
					cumulative += weight[i];
					i++;
				}
				vents[d] = packed[i];
				w[d] = step;
				next += step;
			}
		}

		long[] events = new long[vents.length];
		if (pEvent > 0)
		{
			for (int r = 0; r < vents.length; r++)
			{
				long bits = 0;
				for (int i = 0; i < e; i++)
				{
					if (pEvent >= 1 || rng.nextDouble() < pEvent)
					{
						bits |= 1L << i;
					}
				}
				events[r] = bits;
			}
		}
		// Whether a beast is alive at each update, drawn apart from the events so that adding it
		// left their draws as they were.
		SplittableRandom beasts = new SplittableRandom(settings.seed ^ BEAST_SEED);
		long[] noBeast = new long[vents.length];
		for (int r = 0; r < vents.length; r++)
		{
			long bits = 0;
			for (int t = (start / MineRules.UPDATE_PERIOD + 1) * MineRules.UPDATE_PERIOD; t <= end; t += MineRules.UPDATE_PERIOD)
			{
				if (settings.usualBeasts ? t == MineRules.UPDATE_PERIOD : beasts.nextDouble() < MineRules.noBeastChance(t))
				{
					bits |= 1L << (t / MineRules.UPDATE_PERIOD);
				}
			}
			noBeast[r] = bits;
		}
		return new Runs(start, belief.stability(), vents, w, events, eventTicks, noBeast);
	}

	/** Seeds the beast draws apart from the events' ("lavaBeas"). */
	private static final long BEAST_SEED = 0x6c61766142656173L;

	/** Scores a plan of chamber changes against drawn runs, up to {@code horizon}. */
	public static Result evaluate(Runs runs, ChamberPlan plan, int horizon)
	{
		return evaluate(runs, plan, horizon, 1);
	}

	/**
	 * As {@link #evaluate(Runs, ChamberPlan, int)}, also recording when each run first falls below
	 * {@code floor} (1 tracks collapse itself).
	 */
	public static Result evaluate(Runs runs, ChamberPlan plan, int horizon, int floor)
	{
		Paths p = paths(runs, plan, horizon, floor, new int[0]);
		double[] lowest = new double[MineRules.MAX_STABILITY + 1];
		double[] collapseAt = new double[MineRules.GAME_TICKS + 1];
		double[] belowAt = new double[MineRules.GAME_TICKS + 1];
		for (int r = 0; r < p.size(); r++)
		{
			double w = runs.weight[r];
			lowest[p.lowest[r]] += w;
			if (p.collapse[r] != Paths.NEVER)
			{
				collapseAt[p.collapse[r]] += w;
			}
			if (p.below[r] != Paths.NEVER)
			{
				belowAt[p.below[r]] += w;
			}
		}
		return new Result(runs.start, horizon, lowest, collapseAt, belowAt, floor, runs.vents.length);
	}

	/**
	 * What each run does under one plan: when it first falls below the floor and when it collapses,
	 * and what the vents show at given ticks. Kept per run so that runs can be grouped by what a
	 * check would show, and each group scored on its own.
	 */
	public static final class Paths
	{
		/** In {@link #below} and {@link #collapse}: never, up to the horizon. */
		public static final int NEVER = Integer.MAX_VALUE;

		private final Runs runs;
		/** The tick each run first falls below the floor; the start tick if it already is. */
		final int[] below;
		/** The tick each run collapses. */
		final int[] collapse;
		/** The lowest stability each run reaches, 0 for collapse. */
		final int[] lowest;
		/**
		 * {@code observed[i][r]}: run r's vents (packed) at the end of the i-th observation tick; null
		 * if only stability was kept.
		 */
		final int[][] observed;
		/**
		 * {@code observedStability[i][r]}: run r's stability at the end of the i-th observation tick
		 * (at most 100; a byte, since plans' runs are kept at every update).
		 */
		final byte[][] observedStability;
		/** For each run, the plan's fixes-if-needed it did not need; null if the plan has none. */
		final int[] skipped;

		private Paths(Runs runs, int[] below, int[] collapse, int[] lowest, int[][] observed, byte[][] observedStability,
			int[] skipped)
		{
			this.skipped = skipped;
			this.runs = runs;
			this.below = below;
			this.collapse = collapse;
			this.lowest = lowest;
			this.observed = observed;
			this.observedStability = observedStability;
		}

		public int size()
		{
			return below.length;
		}

		public double weight(int run)
		{
			return runs.weight[run];
		}
	}

	/**
	 * Runs a plan of chamber changes over every run up to {@code horizon}, keeping each run's
	 * outcome, and its vents at each of {@code observeTicks} (ascending, from start to horizon).
	 */
	public static Paths paths(Runs runs, ChamberPlan plan, int horizon, int floor, int[] observeTicks)
	{
		return paths(runs, plan, horizon, floor, observeTicks, true);
	}

	/** As above; {@code keepVents} false keeps only stability at the observation ticks. */
	public static Paths paths(Runs runs, ChamberPlan plan, int horizon, int floor, int[] observeTicks, boolean keepVents)
	{
		int start = runs.start;
		if (horizon < start || horizon > horizonFor(start))
		{
			throw new IllegalArgumentException("horizon " + horizon + " outside " + start + "-" + horizonFor(start));
		}
		for (int i = 0; i < observeTicks.length; i++)
		{
			if (observeTicks[i] < start || observeTicks[i] > horizon || i > 0 && observeTicks[i] < observeTicks[i - 1])
			{
				throw new IllegalArgumentException("bad observation ticks");
			}
		}

		// The ticks where anything can happen, with their chamber status and event index (-1: none can matter).
		int n = 0;
		int[] ticks = new int[horizon - start];
		for (int t = start + 1; t <= horizon; t++)
		{
			if (MineRules.isMoveTick(t) || MineRules.isUpdateTick(t))
			{
				ticks[n++] = t;
			}
		}
		int[] chambers = new int[n];
		int[] eventIndex = new int[n];
		boolean[] move = new boolean[n];
		for (int i = 0, e = 0; i < n; i++)
		{
			chambers[i] = plan.at(ticks[i]);
			move[i] = MineRules.isMoveTick(ticks[i]);
			while (e < runs.eventTicks.length && runs.eventTicks[e] < ticks[i])
			{
				e++;
			}
			eventIndex[i] = e < runs.eventTicks.length && runs.eventTicks[e] == ticks[i] ? e : -1;
		}

		int size = runs.vents.length;
		int[] belowTick = new int[size];
		int[] collapseTick = new int[size];
		int[] lowestOf = new int[size];
		int[][] observed = keepVents ? new int[observeTicks.length][size] : null;
		byte[][] observedStability = new byte[observeTicks.length][size];
		int[] skipped = plan.hasFixesIfNeeded() ? new int[size] : null;
		for (int r = 0; r < size; r++)
		{
			ChamberPlan.Run own = skipped != null ? plan.run() : null;
			int packed = runs.vents[r];
			long bits = runs.events[r];
			int a = Simulator.ventA(packed);
			int b = Simulator.ventB(packed);
			int c = Simulator.ventC(packed);
			int s = runs.stability;
			int min = Math.max(0, Math.min(s, MineRules.MAX_STABILITY));
			int below = s < floor ? start : Paths.NEVER;
			int collapsed = Paths.NEVER;
			int o = 0;
			for (int i = 0; i < n && min > 0; i++)
			{
				while (o < observeTicks.length && observeTicks[o] < ticks[i])
				{
					observe(observed, observedStability, o++, r, a << 16 | b << 8 | c, s);
				}
				boolean event = eventIndex[i] >= 0 && (bits >>> eventIndex[i] & 1) != 0;
				int status = own != null ? own.at(ticks[i], chambers[i], a, b, c) : chambers[i];
				if (move[i] && !event)
				{
					int moved = Simulator.moveVents(a, b, c, status);
					a = Simulator.ventA(moved);
					b = Simulator.ventB(moved);
					c = Simulator.ventC(moved);
				}
				s = Simulator.nextStability(s, a, b, c, ticks[i], event, runs.noBeast(r, ticks[i]));
				if (below == Paths.NEVER && s < floor)
				{
					below = ticks[i];
				}
				if (s <= 0)
				{
					min = 0;
					collapsed = ticks[i];
				}
				else
				{
					min = Math.min(min, s);
				}
			}
			while (o < observeTicks.length)
			{
				observe(observed, observedStability, o++, r, a << 16 | b << 8 | c, s);
			}
			belowTick[r] = below;
			collapseTick[r] = collapsed;
			lowestOf[r] = min;
			if (own != null)
			{
				skipped[r] = own.skipped;
			}
		}
		return new Paths(runs, belowTick, collapseTick, lowestOf, observed, observedStability, skipped);
	}

	/**
	 * Run {@code r} again under {@code plan}, rescued from tick {@code from}: there it is decided
	 * which of chambers B and C need changing to drive their vents towards 50 (blocked below 50,
	 * open above), and {@code timing[mask]} = {mining lost, B fixed at +, C fixed at +} gives when
	 * (mask: 1 B changes, 2 C changes). A fixed chamber is kept so from then on. Writes the run's
	 * stability after each of {@code updates} (ascending) into {@code stability}, and returns
	 * {below-floor tick, collapse tick, mask, mining lost, last fix tick}.
	 */
	static int[] rescue(Runs runs, int r, ChamberPlan plan, int from, int[][] timing, int horizon, int floor,
		int[] updates, byte[] stability)
	{
		int start = runs.start;
		int packed = runs.vents[r];
		long bits = runs.events[r];
		int a = Simulator.ventA(packed);
		int b = Simulator.ventB(packed);
		int c = Simulator.ventC(packed);
		int s = runs.stability;
		int below = s < floor ? start : Paths.NEVER;
		int collapsed = Paths.NEVER;
		int mask = -1;
		int wantB = 0;
		int wantC = 0;
		int fixB = Integer.MAX_VALUE;
		int fixC = Integer.MAX_VALUE;
		ChamberPlan.Run own = plan.run();
		int e = 0;
		int o = 0;
		for (int t = start + 1; t <= horizon && collapsed == Paths.NEVER; t++)
		{
			boolean move = MineRules.isMoveTick(t);
			if (!move && !MineRules.isUpdateTick(t))
			{
				continue;
			}
			while (o < updates.length && updates[o] < t)
			{
				stability[o++] = clamp(s);
			}
			int chambers = own.at(t, plan.at(t), a, b, c);
			if (mask < 0 && t > from)
			{
				int planned = chambers;
				wantB = towardHalf(MineRules.CHAMBER_B, b, planned);
				wantC = towardHalf(MineRules.CHAMBER_C, c, planned);
				mask = (wantB != (planned & MineRules.CHAMBER_B) ? 1 : 0) | (wantC != (planned & MineRules.CHAMBER_C) ? 2 : 0);
				fixB = (mask & 1) != 0 ? from + timing[mask][1] : Integer.MAX_VALUE;
				fixC = (mask & 2) != 0 ? from + timing[mask][2] : Integer.MAX_VALUE;
			}
			if (t >= fixB)
			{
				chambers = chambers & ~MineRules.CHAMBER_B | wantB;
			}
			if (t >= fixC)
			{
				chambers = chambers & ~MineRules.CHAMBER_C | wantC;
			}
			while (e < runs.eventTicks.length && runs.eventTicks[e] < t)
			{
				e++;
			}
			boolean event = e < runs.eventTicks.length && runs.eventTicks[e] == t && (bits >>> e & 1) != 0;
			if (move && !event)
			{
				int moved = Simulator.moveVents(a, b, c, chambers);
				a = Simulator.ventA(moved);
				b = Simulator.ventB(moved);
				c = Simulator.ventC(moved);
			}
			s = Simulator.nextStability(s, a, b, c, t, event, runs.noBeast(r, t));
			if (below == Paths.NEVER && s < floor)
			{
				below = t;
			}
			if (s <= 0)
			{
				collapsed = t;
			}
		}
		while (o < updates.length)
		{
			stability[o++] = clamp(s);
		}
		mask = Math.max(mask, 0);
		int lastFix = Math.max(fixB == Integer.MAX_VALUE ? from : fixB, fixC == Integer.MAX_VALUE ? from : fixC);
		return new int[]{below, collapsed, mask, timing[mask][0], lastFix};
	}

	/** The chamber bit that drives a vent towards 50: blocked (it rises) below 50, open above. */
	private static int towardHalf(int bit, int vent, int planned)
	{
		return vent < 50 ? bit : vent > 50 ? 0 : planned & bit;
	}

	private static byte clamp(int s)
	{
		return (byte) Math.max(-100, Math.min(MineRules.MAX_STABILITY, s));
	}

	private static void observe(int[][] vents, byte[][] stability, int i, int r, int packed, int s)
	{
		if (vents != null)
		{
			vents[i][r] = packed;
		}
		stability[i][r] = (byte) Math.max(-100, Math.min(MineRules.MAX_STABILITY, s));
	}
}
