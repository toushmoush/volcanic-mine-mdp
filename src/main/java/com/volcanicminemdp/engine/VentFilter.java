package com.volcanicminemdp.engine;

import java.util.Arrays;

/**
 * A discrete Bayesian filter over the three vent values. It holds a probability for every
 * combination (A, B, C) in 0-100, advances all of them with the {@link Simulator}'s rules each tick,
 * and keeps only those consistent with what the client shows: the checked vents and the current
 * stability. Chamber states and the tick are known exactly, so the vents are the only hidden state,
 * plus whether a silent event fired on an event tick.
 *
 * <p>Stability is observed every tick, so every surviving combination agrees on it and it is kept
 * as a single value. Storage is a dense grid of 101^3 doubles, scanned only inside the bounding box
 * of combinations still possible.
 */
public final class VentFilter
{
	/** Vent value meaning "not checked": the varbit reads 127. */
	public static final int UNKNOWN = -1;
	/** Whether a lava beast is alive at an update: not known (as in traces without NPCs), none, one. */
	public static final int BEAST_UNKNOWN = -1;
	public static final int NO_BEAST = 0;
	public static final int BEAST = 1;
	/**
	 * Chance that an update comes out 1 above, and separately 1 below, the formula with its beast
	 * term. Over 20 games, 4 updates are still off by one: one in game 2 where the client lost the
	 * beast on a scene reload (now ignored, see {@link LavaBeasts}), and three +1s in one half of
	 * 2026-12-11T23:21Z, unexplained. Kept small so such an update is weighed, not a reset.
	 */
	static final double OFF_BY_ONE = 0.01;

	private static final int N = MineRules.VENT_MAX + 1;

	/** Assumptions the filter cannot learn within one game. */
	public static final class Settings
	{
		/**
		 * The stated ranges: vents start in 30-70 and re-roll in 25-75 (UVM, masterByro). Every value
		 * pinned down so far fits them; a game that does not will show up as a reset.
		 */
		public static final Settings DEFAULT = new Settings(30, 70, 25, 75, 0.1);

		final int startLow;
		final int startHigh;
		final int rerollLow;
		final int rerollHigh;
		final double silentEventProbability;

		/**
		 * @param silentEventProbability chance that an event fires on an event tick with no earthquake
		 *                               message, replacing its vent move and stability update
		 */
		public Settings(int startLow, int startHigh, int rerollLow, int rerollHigh, double silentEventProbability)
		{
			checkRange(startLow, startHigh);
			checkRange(rerollLow, rerollHigh);
			if (!(silentEventProbability >= 0 && silentEventProbability < 1))
			{
				throw new IllegalArgumentException("probability out of range: " + silentEventProbability);
			}
			this.startLow = startLow;
			this.startHigh = startHigh;
			this.rerollLow = rerollLow;
			this.rerollHigh = rerollHigh;
			this.silentEventProbability = silentEventProbability;
		}

		private static void checkRange(int low, int high)
		{
			if (low < MineRules.VENT_MIN || high > MineRules.VENT_MAX || low > high)
			{
				throw new IllegalArgumentException("bad vent range " + low + "-" + high);
			}
		}
	}

	/** Receives each possible vent combination and its probability. */
	public interface StateConsumer
	{
		void accept(int ventA, int ventB, int ventC, double probability);
	}

	private final Settings settings;
	private double[] weights = new double[N * N * N];
	private double[] scratch = new double[N * N * N];
	/** Inclusive bounding box of non-zero cells, per vent. */
	private final int[] low = new int[3];
	private final int[] high = new int[3];

	private int elapsed;
	private int stability;
	/** The stability shown just before the latest update: the last change is stability minus this. */
	private int previousStability;
	private final int[] observed = {UNKNOWN, UNKNOWN, UNKNOWN};
	private int resets;

	private VentFilter(Settings settings, int elapsed, int stability)
	{
		this.settings = settings;
		this.elapsed = elapsed;
		this.stability = stability;
		this.previousStability = stability;
	}

	/** An independent copy, to read on another thread while this one moves on. */
	public VentFilter copy()
	{
		VentFilter f = new VentFilter(settings, elapsed, stability);
		f.weights = weights.clone();
		f.scratch = new double[weights.length];
		System.arraycopy(low, 0, f.low, 0, 3);
		System.arraycopy(high, 0, f.high, 0, 3);
		f.previousStability = previousStability;
		System.arraycopy(observed, 0, f.observed, 0, 3);
		f.resets = resets;
		return f;
	}

	/** The belief when the game starts: unchecked vents uniform over the start range. */
	public static VentFilter atGameStart(Settings settings)
	{
		VentFilter f = new VentFilter(settings, 0, MineRules.START_STABILITY);
		f.fillUniform(settings.startLow, settings.startHigh);
		return f;
	}

	/**
	 * The belief just after the 5:00 re-roll: every vent unchecked and uniform over the re-roll
	 * range, whatever came before; only the stability carries over.
	 */
	public static VentFilter afterReroll(Settings settings, int stability)
	{
		VentFilter f = new VentFilter(settings, MineRules.REROLL_TICK, stability);
		f.fillUniform(settings.rerollLow, settings.rerollHigh);
		return f;
	}

	/** A belief certain of every vent, as when all three are checked at {@code state}'s tick. */
	public static VentFilter known(MineState state, Settings settings)
	{
		VentFilter f = new VentFilter(settings, state.elapsed(), state.stability());
		f.observed[0] = state.ventA();
		f.observed[1] = state.ventB();
		f.observed[2] = state.ventC();
		f.fillUniform(MineRules.VENT_MIN, MineRules.VENT_MAX);
		return f;
	}

	/**
	 * Advances to the next tick and conditions on what the client shows at the end of it.
	 *
	 * @param chambers   the chamber status during this tick (a change on a move tick applies to it)
	 * @param earthquake whether an earthquake message appeared this tick
	 * @param ventA      the vent's value, or {@link #UNKNOWN} if not checked (likewise B, C)
	 * @param stability  the stability shown
	 */
	public void advance(int chambers, boolean earthquake, int ventA, int ventB, int ventC, int stability)
	{
		advance(chambers, earthquake, ventA, ventB, ventC, stability, BEAST_UNKNOWN);
	}

	/**
	 * As {@link #advance(int, boolean, int, int, int, int)}, also told whether a lava beast is alive
	 * at this tick's update ({@link #NO_BEAST}, {@link #BEAST}, or {@link #BEAST_UNKNOWN}: then the
	 * usual chances, {@link MineRules#noBeastChance}).
	 */
	public void advance(int chambers, boolean earthquake, int ventA, int ventB, int ventC, int stability, int beast)
	{
		int next = elapsed + 1;
		if (next > MineRules.GAME_TICKS)
		{
			throw new IllegalStateException("the game is over at tick " + MineRules.GAME_TICKS);
		}
		int[] seen = {ventA, ventB, ventC};
		boolean move = MineRules.isMoveTick(next);
		boolean update = MineRules.isUpdateTick(next) || next == MineRules.ERUPTION_TICK;
		boolean eventMatters = MineRules.isEventTick(next) && (move || MineRules.isUpdateTick(next));
		double pEvent = !eventMatters ? 0 : earthquake ? 1 : settings.silentEventProbability;

		if (move || update)
		{
			double noBeast = beast == NO_BEAST ? 1 : beast == BEAST ? 0 : MineRules.noBeastChance(next);
			propagate(next, chambers, move, pEvent, noBeast, seen, stability);
		}
		else if (!Arrays.equals(seen, observed))
		{
			condition(seen);
		}
		if (MineRules.isUpdateTick(next))
		{
			this.previousStability = this.stability;
		}
		this.stability = stability;
		this.elapsed = next;
		System.arraycopy(seen, 0, observed, 0, 3);

		if (normalize() == 0)
		{
			reset();
		}
		if (next == MineRules.REROLL_TICK)
		{
			// The update above used the old vents; now they re-roll, and the checks are cleared.
			Arrays.fill(weights, 0);
			fillUniform(settings.rerollLow, settings.rerollHigh);
		}
	}

	private void propagate(int next, int chambers, boolean move, double pEvent, double noBeast, int[] seen, int shown)
	{
		Arrays.fill(scratch, 0);
		int[] nLow = {N, N, N};
		int[] nHigh = {-1, -1, -1};
		for (int a = low[0]; a <= high[0]; a++)
		{
			for (int b = low[1]; b <= high[1]; b++)
			{
				int row = (a * N + b) * N;
				for (int c = low[2]; c <= high[2]; c++)
				{
					double w = weights[row + c];
					if (w == 0)
					{
						continue;
					}
					// Without the event: the normal move and update.
					if (pEvent < 1)
					{
						int na = a;
						int nb = b;
						int nc = c;
						if (move)
						{
							int moved = Simulator.moveVents(a, b, c, chambers);
							na = Simulator.ventA(moved);
							nb = Simulator.ventB(moved);
							nc = Simulator.ventC(moved);
						}
						if (MineRules.isUpdateTick(next))
						{
							// The formula, +1 if no beast is alive, and now and then 1 off that either way.
							int raw = stability + MineRules.stabilityChange(na, nb, nc);
							double plain = w * (1 - pEvent);
							for (int bonus = 0; bonus <= MineRules.NO_BEAST_BONUS; bonus += MineRules.NO_BEAST_BONUS)
							{
								double pb = plain * (bonus == 0 ? 1 - noBeast : noBeast);
								if (pb == 0)
								{
									continue;
								}
								for (int off = -1; off <= 1; off++)
								{
									int s = Math.min(MineRules.MAX_STABILITY, raw + bonus + off);
									addIfConsistent(na, nb, nc, s, pb * (off == 0 ? 1 - 2 * OFF_BY_ONE : OFF_BY_ONE), seen, shown, nLow, nHigh);
								}
							}
						}
						else
						{
							int s = Simulator.nextStability(stability, na, nb, nc, next, false, false);
							addIfConsistent(na, nb, nc, s, w * (1 - pEvent), seen, shown, nLow, nHigh);
						}
					}
					// With the event: nothing moves or updates.
					if (pEvent > 0)
					{
						int s = Simulator.nextStability(stability, a, b, c, next, true, false);
						addIfConsistent(a, b, c, s, w * pEvent, seen, shown, nLow, nHigh);
					}
				}
			}
		}
		double[] t = weights;
		weights = scratch;
		scratch = t;
		System.arraycopy(nLow, 0, low, 0, 3);
		System.arraycopy(nHigh, 0, high, 0, 3);
	}

	private void addIfConsistent(int a, int b, int c, int s, double w, int[] seen, int shown, int[] nLow, int[] nHigh)
	{
		boolean stabilityMatches = s == shown || (s <= 0 && shown <= 0);
		if (!stabilityMatches || !matches(a, b, c, seen))
		{
			return;
		}
		scratch[(a * N + b) * N + c] += w;
		grow(nLow, nHigh, a, b, c);
	}

	private void condition(int[] seen)
	{
		int[] nLow = {N, N, N};
		int[] nHigh = {-1, -1, -1};
		for (int a = low[0]; a <= high[0]; a++)
		{
			for (int b = low[1]; b <= high[1]; b++)
			{
				int row = (a * N + b) * N;
				for (int c = low[2]; c <= high[2]; c++)
				{
					if (weights[row + c] == 0)
					{
						continue;
					}
					if (matches(a, b, c, seen))
					{
						grow(nLow, nHigh, a, b, c);
					}
					else
					{
						weights[row + c] = 0;
					}
				}
			}
		}
		System.arraycopy(nLow, 0, low, 0, 3);
		System.arraycopy(nHigh, 0, high, 0, 3);
	}

	private static boolean matches(int a, int b, int c, int[] seen)
	{
		return (seen[0] == UNKNOWN || seen[0] == a)
			&& (seen[1] == UNKNOWN || seen[1] == b)
			&& (seen[2] == UNKNOWN || seen[2] == c);
	}

	private static void grow(int[] nLow, int[] nHigh, int a, int b, int c)
	{
		nLow[0] = Math.min(nLow[0], a);
		nHigh[0] = Math.max(nHigh[0], a);
		nLow[1] = Math.min(nLow[1], b);
		nHigh[1] = Math.max(nHigh[1], b);
		nLow[2] = Math.min(nLow[2], c);
		nHigh[2] = Math.max(nHigh[2], c);
	}

	/** Scales the weights to sum to 1. Returns the sum before scaling. */
	private double normalize()
	{
		double total = 0;
		if (high[0] < 0)
		{
			return 0;
		}
		for (int a = low[0]; a <= high[0]; a++)
		{
			for (int b = low[1]; b <= high[1]; b++)
			{
				int row = (a * N + b) * N;
				for (int c = low[2]; c <= high[2]; c++)
				{
					total += weights[row + c];
				}
			}
		}
		if (total > 0)
		{
			for (int a = low[0]; a <= high[0]; a++)
			{
				for (int b = low[1]; b <= high[1]; b++)
				{
					int row = (a * N + b) * N;
					for (int c = low[2]; c <= high[2]; c++)
					{
						weights[row + c] /= total;
					}
				}
			}
		}
		return total;
	}

	/**
	 * Nothing survived: the observations contradict the model or its assumptions (a prior range,
	 * an unforeseen event). Start again from everything consistent with what is shown now.
	 */
	private void reset()
	{
		resets++;
		Arrays.fill(weights, 0);
		fillUniform(MineRules.VENT_MIN, MineRules.VENT_MAX);
	}

	/** Uniform over [lo, hi] for unchecked vents, the shown value for checked ones. */
	private void fillUniform(int lo, int hi)
	{
		int[] from = new int[3];
		int[] to = new int[3];
		for (int v = 0; v < 3; v++)
		{
			from[v] = observed[v] == UNKNOWN ? lo : observed[v];
			to[v] = observed[v] == UNKNOWN ? hi : observed[v];
		}
		double w = 1.0 / ((to[0] - from[0] + 1) * (to[1] - from[1] + 1) * (to[2] - from[2] + 1));
		for (int a = from[0]; a <= to[0]; a++)
		{
			for (int b = from[1]; b <= to[1]; b++)
			{
				for (int c = from[2]; c <= to[2]; c++)
				{
					weights[(a * N + b) * N + c] = w;
				}
			}
		}
		System.arraycopy(from, 0, low, 0, 3);
		System.arraycopy(to, 0, high, 0, 3);
	}

	/** Whether vent 0 (A), 1 (B) or 2 (C) is checked, so the client shows its value. */
	public boolean checked(int vent)
	{
		return observed[vent] != UNKNOWN;
	}

	/** Ticks elapsed since the game started. */
	public int elapsed()
	{
		return elapsed;
	}

	public int stability()
	{
		return stability;
	}

	/** The change at the latest update, as shown (0 before the first, or when an event cancelled it). */
	public int lastChange()
	{
		return stability - previousStability;
	}

	/** How many times the observations ruled out every combination and the filter started over. */
	public int resets()
	{
		return resets;
	}

	/** The probability of each value 0-100 for vent 0 (A), 1 (B) or 2 (C). */
	public double[] marginal(int vent)
	{
		double[] m = new double[N];
		forEach((a, b, c, p) -> m[vent == 0 ? a : vent == 1 ? b : c] += p);
		return m;
	}

	/** The number of vent combinations still possible. */
	public int candidates()
	{
		int[] count = {0};
		forEach((a, b, c, p) -> count[0]++);
		return count[0];
	}

	/** Visits every possible combination with its probability. */
	public void forEach(StateConsumer consumer)
	{
		if (high[0] < 0)
		{
			return;
		}
		for (int a = low[0]; a <= high[0]; a++)
		{
			for (int b = low[1]; b <= high[1]; b++)
			{
				int row = (a * N + b) * N;
				for (int c = low[2]; c <= high[2]; c++)
				{
					double w = weights[row + c];
					if (w > 0)
					{
						consumer.accept(a, b, c, w);
					}
				}
			}
		}
	}

	/**
	 * The smallest range of values holding at least {@code mass} of the vent's probability, found by
	 * trimming the less likely end first. Returns {low, high}.
	 */
	public int[] credibleInterval(int vent, double mass)
	{
		double[] m = marginal(vent);
		int lo = 0;
		int hi = N - 1;
		while (lo < hi && m[lo] == 0)
		{
			lo++;
		}
		while (hi > lo && m[hi] == 0)
		{
			hi--;
		}
		double outside = 0;
		while (lo < hi)
		{
			double drop = Math.min(m[lo], m[hi]);
			if (outside + drop > 1 - mass + 1e-12)
			{
				break;
			}
			outside += drop;
			if (m[lo] <= m[hi])
			{
				lo++;
			}
			else
			{
				hi--;
			}
		}
		return new int[]{lo, hi};
	}
}
