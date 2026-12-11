package com.volcanicminemdp.engine;

/**
 * Points and experience, from the OSRS wiki (Volcanic Mine page, read 2026-12-11) and confirmed
 * where the traces cover them. Solo, one boulder.
 */
public final class Rewards
{
	/** Boulder stage hit points, stages 1-5. The first four are confirmed at 41 hits each. */
	static final int[] STAGE_HITS = {41, 41, 41, 41, 61};
	/**
	 * Chance a hit yields an ore fragment instead of a chip, by stage: giant (attached), giant,
	 * large, medium, small. Trace 2 had 1, 3, 4 and 7 fragments in the 41 hits of stages 1-4.
	 */
	static final double[] FRAGMENT_CHANCE = {1.0 / 20, 1.0 / 12, 1.0 / 8, 1.0 / 5, 1.0 / 3};
	public static final int STAGES = STAGE_HITS.length;

	static final int CHIP_POINTS = 1;
	static final int CHIP_XP = 5;
	/** Each block or unblock of a chamber, for at most {@link #MAX_FLIPS} per game (300 points). */
	static final int FLIP_POINTS = 50;
	static final int MAX_FLIPS = 6;
	/** Checking an unchecked vent. Whether re-checks or later halves pay again is not established. */
	static final int CHECK_POINTS = 50;
	/** For finishing the fifth stage (wiki; not yet seen in a trace). */
	static final int COMPLETION_POINTS = 100;
	/** Paid by Petrified Pete after leaving alive; dying loses the points, not XP already gained. */
	static final double XP_PER_POINT = 3.8;
	/** No mining or fixing with under 30 seconds left: from the eruption on. */
	static final int LAST_ACTION_TICK = MineRules.ERUPTION_TICK - 1;

	private Rewards()
	{
	}
}
