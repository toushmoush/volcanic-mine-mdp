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
		 * @param eventProbability chance of an event on each cycle tick with a move or an update
		 * @param simulations      forward runs per evaluation (more when every combination is run)
		 * @param seed             fixes the random draws
		 */
		public Settings(double eventProbability, int simulations, long seed)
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

		private Runs(int start, int stability, int[] vents, double[] weight, long[] events, int[] eventTicks)
		{
			this.start = start;
			this.stability = stability;
			this.vents = vents;
			this.weight = weight;
			this.events = events;
			this.eventTicks = eventTicks;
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
		boolean random = pEvent > 0 && pEvent < 1;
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
		return new Runs(start, belief.stability(), vents, w, events, eventTicks);
	}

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
		int start = runs.start;
		if (horizon < start || horizon > horizonFor(start))
		{
			throw new IllegalArgumentException("horizon " + horizon + " outside " + start + "-" + horizonFor(start));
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

		double[] lowest = new double[MineRules.MAX_STABILITY + 1];
		double[] collapseAt = new double[MineRules.GAME_TICKS + 1];
		double[] belowAt = new double[MineRules.GAME_TICKS + 1];
		for (int r = 0; r < runs.vents.length; r++)
		{
			int packed = runs.vents[r];
			long bits = runs.events[r];
			int a = Simulator.ventA(packed);
			int b = Simulator.ventB(packed);
			int c = Simulator.ventC(packed);
			int s = runs.stability;
			int min = Math.max(0, Math.min(s, MineRules.MAX_STABILITY));
			boolean below = s < floor;
			if (below)
			{
				belowAt[start] += runs.weight[r];
			}
			for (int i = 0; i < n && min > 0; i++)
			{
				boolean event = eventIndex[i] >= 0 && (bits >>> eventIndex[i] & 1) != 0;
				if (move[i] && !event)
				{
					int moved = Simulator.moveVents(a, b, c, chambers[i]);
					a = Simulator.ventA(moved);
					b = Simulator.ventB(moved);
					c = Simulator.ventC(moved);
				}
				s = Simulator.nextStability(s, a, b, c, ticks[i], event);
				if (!below && s < floor)
				{
					below = true;
					belowAt[ticks[i]] += runs.weight[r];
				}
				if (s <= 0)
				{
					min = 0;
					collapseAt[ticks[i]] += runs.weight[r];
				}
				else
				{
					min = Math.min(min, s);
				}
			}
			lowest[min] += runs.weight[r];
		}
		return new Result(start, horizon, lowest, collapseAt, belowAt, floor, runs.vents.length);
	}
}
