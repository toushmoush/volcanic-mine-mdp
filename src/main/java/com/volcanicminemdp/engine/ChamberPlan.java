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

	private ChamberPlan(int[] ticks, int[] chambers)
	{
		this.ticks = ticks;
		this.chambers = chambers;
	}

	/** No changes: the chambers stay as they are. */
	public static ChamberPlan constant(int chambers)
	{
		return new ChamberPlan(new int[]{Integer.MIN_VALUE}, new int[]{chambers});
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
		return new ChamberPlan(t, c);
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
