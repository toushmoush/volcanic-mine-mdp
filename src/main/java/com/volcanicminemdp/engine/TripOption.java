package com.volcanicminemdp.engine;

/**
 * One way to leave the boulder and do something: toggle chambers, check vents, or leave the game.
 * Trips are anchored to the boulder because where the player stands depends on the stage, and the
 * map is wide: a trip to A from the west side is not a trip to A from the east.
 */
public final class TripOption
{
	public enum Anchor
	{
		/** From the start of the game, on the way to stage 1. */
		START,
		/** Out from stage k mid-stage and back to it. */
		AT,
		/** During the move from stage k to stage k + 1, replacing the direct walk. */
		AFTER,
		/** Out of the mine. */
		EXIT
	}

	/** What a stop does. */
	public enum Kind
	{
		TOGGLE, CHECK
	}

	public final String name;
	public final Anchor anchor;
	/** The stage the trip is anchored to (AT, AFTER); 0 otherwise. */
	public final int stage;
	/** Ticks from leaving to being back at the boulder (or out of the mine, or at stage 1). */
	public final double total;
	/** The same move without the trip, in the same source's numbers: 0 for AT trips. */
	public final double direct;
	final Kind[] kinds;
	/** Chamber or vent, 0-2. */
	final int[] targets;
	/** Ticks from leaving to each stop's effect. */
	final double[] offsets;

	public TripOption(String name, Anchor anchor, int stage, double total, double direct, Kind[] kinds, int[] targets, double[] offsets)
	{
		if (kinds.length != targets.length || kinds.length != offsets.length || total < direct)
		{
			throw new IllegalArgumentException("bad trip " + name);
		}
		this.name = name;
		this.anchor = anchor;
		this.stage = stage;
		this.total = total;
		this.direct = direct;
		this.kinds = kinds;
		this.targets = targets;
		this.offsets = offsets;
	}

	/** Ticks this trip adds over the direct move. */
	public double extra()
	{
		return total - direct;
	}

	public int stops()
	{
		return kinds.length;
	}

	/** What stop {@code i} does. */
	public Kind kind(int i)
	{
		return kinds[i];
	}

	/** The vent (0-2, A-C) stop {@code i} checks, or whose chamber it changes. */
	public int target(int i)
	{
		return targets[i];
	}

	public boolean toggles()
	{
		for (Kind k : kinds)
		{
			if (k == Kind.TOGGLE)
			{
				return true;
			}
		}
		return false;
	}

	@Override
	public String toString()
	{
		return name;
	}
}
