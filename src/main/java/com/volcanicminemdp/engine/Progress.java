package com.volcanicminemdp.engine;

/** Where the player stands, apart from the vents: points, flips, chambers and the boulder. */
public final class Progress
{
	final int points;
	final int flipsUsed;
	final int chambers;
	/** Boulder stage 1-5, or 6 once the boulder is finished. */
	final int stage;
	/** Hits left in the current stage. */
	final int hitsLeft;
	/** Ticks until the boulder can be mined again after a stage change; 0 if it can be now. */
	final int floatTicks;

	public Progress(int points, int flipsUsed, int chambers, int stage, int hitsLeft, int floatTicks)
	{
		if (stage < 1 || stage > Rewards.STAGES + 1 || hitsLeft < 0 || flipsUsed < 0 || floatTicks < 0)
		{
			throw new IllegalArgumentException("bad progress");
		}
		this.points = points;
		this.flipsUsed = flipsUsed;
		this.chambers = chambers;
		this.stage = stage;
		this.hitsLeft = stage > Rewards.STAGES ? 0 : hitsLeft;
		this.floatTicks = floatTicks;
	}

	/** Whether the last stage is finished: nothing is left to mine. */
	public boolean boulderDone()
	{
		return stage > Rewards.STAGES;
	}

	/** The start of a game: no points, the first stage untouched. */
	public static Progress start(int chambers)
	{
		return new Progress(0, 0, chambers, 1, Rewards.STAGE_HITS[0], 0);
	}
}
