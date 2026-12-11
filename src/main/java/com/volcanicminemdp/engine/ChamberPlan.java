package com.volcanicminemdp.engine;

import java.util.Arrays;

/**
 * Which chambers are blocked on each future tick: the current status, then planned changes (the
 * player fixing a chamber, or one becoming blocked). A change at tick t is in effect during t, so
 * on a move tick it applies to that move, as in the game.
 */
public final class ChamberPlan
{
	private final int[] ticks;
	private final int[] chambers;
	/**
	 * Fixes made only if needed: the planned change of chamber {@code fixBits[k]} at
	 * {@code fixTicks[k]} (ascending) is made only in runs where it drives that vent towards 50,
	 * judged on the run's vent then. The player has just checked it and sees which way it is.
	 */
	private final int[] fixTicks;
	private final int[] fixBits;

	private ChamberPlan(int[] ticks, int[] chambers, int[] fixTicks, int[] fixBits)
	{
		this.ticks = ticks;
		this.chambers = chambers;
		this.fixTicks = fixTicks;
		this.fixBits = fixBits;
	}

	/** No changes: the chambers stay as they are. */
	public static ChamberPlan constant(int chambers)
	{
		return new ChamberPlan(new int[]{Integer.MIN_VALUE}, new int[]{chambers}, new int[0], new int[0]);
	}

	/** This plan, with its change of chamber {@code bit} at {@code elapsed} made only if needed. */
	public ChamberPlan ifNeeded(int elapsed, int bit)
	{
		if (fixTicks.length > 0 && elapsed < fixTicks[fixTicks.length - 1])
		{
			throw new IllegalArgumentException("fixes must be in tick order: " + elapsed);
		}
		int[] t = Arrays.copyOf(fixTicks, fixTicks.length + 1);
		int[] b = Arrays.copyOf(fixBits, fixBits.length + 1);
		t[t.length - 1] = elapsed;
		b[b.length - 1] = bit;
		return new ChamberPlan(ticks, chambers, t, b);
	}

	public boolean hasFixesIfNeeded()
	{
		return fixTicks.length > 0;
	}

	/**
	 * A fix is left out when the vent is within this of 50 (the user: flipping a vent just off 50
	 * costs more time than it saves); the chamber stays as it was before it.
	 */
	public static final int NEAR_HALF = 10;

	/** One run's chambers under this plan, its fixes-if-needed decided on its own vents. */
	public final class Run
	{
		private int flipped;
		private int next;
		/** Fixes not made in this run (the chamber was already right, or the vent near 50), by bit. */
		public int skipped;

		/**
		 * The chamber status during tick {@code elapsed} (visited in ascending order), given the
		 * run's vents before that tick's move.
		 */
		public int at(int elapsed, int planned, int a, int b, int c)
		{
			int status = planned ^ flipped;
			while (next < fixTicks.length && fixTicks[next] <= elapsed)
			{
				int k = next++;
				int bit = fixBits[k];
				int vent = bit == MineRules.CHAMBER_A ? a : bit == MineRules.CHAMBER_B ? b : c;
				int before = (status ^ bit) & bit;
				int want = vent < 50 - NEAR_HALF ? bit : vent > 50 + NEAR_HALF ? 0 : before;
				if ((status & bit) != want)
				{
					flipped ^= bit;
					status ^= bit;
					skipped |= 1 << k;
				}
			}
			return status;
		}
	}

	public Run run()
	{
		return new Run();
	}

	/** This plan, then the chambers set to {@code status} from tick {@code elapsed} on. */
	public ChamberPlan then(int elapsed, int status)
	{
		if (elapsed <= ticks[ticks.length - 1])
		{
			throw new IllegalArgumentException("changes must be in tick order: " + elapsed);
		}
		int[] t = Arrays.copyOf(ticks, ticks.length + 1);
		int[] c = Arrays.copyOf(chambers, chambers.length + 1);
		t[t.length - 1] = elapsed;
		c[c.length - 1] = status;
		return new ChamberPlan(t, c, fixTicks, fixBits);
	}

	/** The chamber status during tick {@code elapsed}. */
	public int at(int elapsed)
	{
		int i = ticks.length - 1;
		while (ticks[i] > elapsed)
		{
			i--;
		}
		return chambers[i];
	}
}
