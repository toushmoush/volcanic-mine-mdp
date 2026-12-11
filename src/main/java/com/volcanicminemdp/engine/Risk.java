package com.volcanicminemdp.engine;

import java.util.SplittableRandom;

/**
 * How likely the mine is to collapse, or stability to fall below a threshold, between now and a
 * horizon: the filter's belief over the vents, run forward with the {@link Simulator} under a plan
 * of chamber changes.
 *
 * <p>Future events (each cancelling a tick's move and update) branch the stability path in ways
 * that do not merge, so they are sampled rather than enumerated. When the belief holds few enough
 * vent combinations, each is simulated with its own weight and several event draws; otherwise
 * combinations are drawn by weight. The random seed is fixed, so the same belief and plan always
 * give the same answer, and different plans for the same belief see the same draws, which keeps
 * comparisons between plans steady.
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

	/** The outcome distribution from one evaluation. */
	public static final class Result
	{
		private final int start;
		private final int horizon;
		/** Probability that the lowest stability reached is i; index 0 means collapse. */
		private final double[] lowest;
		/** Probability of collapsing on each tick. */
		private final double[] collapseAt;
		private final int runs;

		private Result(int start, int horizon, double[] lowest, double[] collapseAt, int runs)
		{
			this.start = start;
			this.horizon = horizon;
			this.lowest = lowest;
			this.collapseAt = collapseAt;
			this.runs = runs;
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
		int start = belief.elapsed();
		if (horizon < start || horizon > horizonFor(start))
		{
			throw new IllegalArgumentException("horizon " + horizon + " outside " + start + "-" + horizonFor(start));
		}

		// The ticks where anything can happen, with their chamber status and whether an event could matter.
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
		boolean[] eventable = new boolean[n];
		for (int i = 0; i < n; i++)
		{
			chambers[i] = plan.at(ticks[i]);
			eventable[i] = MineRules.isEventTick(ticks[i]);
		}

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
		double[] lowest = new double[MineRules.MAX_STABILITY + 1];
		double[] collapseAt = new double[MineRules.GAME_TICKS + 1];
		int stability = belief.stability();
		int runs = 0;

		if (count <= settings.simulations)
		{
			int copies = random ? Math.max(1, settings.simulations / count) : 1;
			for (int i = 0; i < count; i++)
			{
				for (int r = 0; r < copies; r++)
				{
					run(packed[i], weight[i] / copies, stability, ticks, chambers, eventable, n, pEvent, rng, lowest, collapseAt);
					runs++;
				}
			}
		}
		else
		{
			// Systematic resampling: draw i is the combination where the cumulative weight passes (u + i) / N.
			int draws = settings.simulations;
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
				run(packed[i], step, stability, ticks, chambers, eventable, n, pEvent, rng, lowest, collapseAt);
				runs++;
				next += step;
			}
		}
		return new Result(start, horizon, lowest, collapseAt, runs);
	}

	private static void run(int vents, double w, int stability, int[] ticks, int[] chambers, boolean[] eventable,
		int n, double pEvent, SplittableRandom rng, double[] lowest, double[] collapseAt)
	{
		int a = Simulator.ventA(vents);
		int b = Simulator.ventB(vents);
		int c = Simulator.ventC(vents);
		int s = stability;
		int min = Math.max(0, Math.min(s, MineRules.MAX_STABILITY));
		for (int i = 0; i < n && min > 0; i++)
		{
			int t = ticks[i];
			boolean event = eventable[i] && pEvent > 0 && (pEvent >= 1 || rng.nextDouble() < pEvent);
			if (!event && MineRules.isMoveTick(t))
			{
				int moved = Simulator.moveVents(a, b, c, chambers[i]);
				a = Simulator.ventA(moved);
				b = Simulator.ventB(moved);
				c = Simulator.ventC(moved);
			}
			s = Simulator.nextStability(s, a, b, c, t, event);
			if (s <= 0)
			{
				min = 0;
				collapseAt[t] += w;
			}
			else
			{
				min = Math.min(min, s);
			}
		}
		lowest[min] += w;
	}
}
