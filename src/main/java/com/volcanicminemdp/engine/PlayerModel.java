package com.volcanicminemdp.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The player's setup: how fast they mine, what their fragments are worth, and the trips available
 * to them with their timings. Everything the planner knows about the player comes from here, so a
 * different setup is a different model, not different code.
 */
public final class PlayerModel
{
	/**
	 * Trips measured from the user's own trace 2. Stage 3 to 4 (stage 3 finished at e=779): rock at
	 * +11, block B +15, unblock +18, block +19, mining stage 4 from +31, about what a bare stage
	 * change costs. Direct is the notes' 26 so that the extra matches the measured transition.
	 */
	static final List<TripOption> TRACE_2_TRIPS = Collections.unmodifiableList(java.util.Arrays.asList(
		new TripOption("after stage 3: rock, block B, unblock B, block B on the way (measured)",
			TripOption.Anchor.AFTER, 3, 32, 26,
			new TripOption.Kind[]{TripOption.Kind.TOGGLE, TripOption.Kind.TOGGLE, TripOption.Kind.TOGGLE},
			new int[]{1, 1, 1}, new double[]{15, 18, 19}),
		new TripOption("after stage 3: rock, block B, unblock B on the way (from the measured)",
			TripOption.Anchor.AFTER, 3, 31, 26,
			new TripOption.Kind[]{TripOption.Kind.TOGGLE, TripOption.Kind.TOGGLE},
			new int[]{1, 1}, new double[]{15, 18})));

	/**
	 * The user's setup from trace 2 (89 Mining, dragon pickaxe, prospector outfit), with trip times
	 * from masterByro's notes ({@link UvmTimes}) plus the user's measured ones, until more are measured.
	 */
	public static final PlayerModel TRACE_2 = new PlayerModel(
		113.0 / 41, // last stage: 41 hits in 113 ticks, uninterrupted
		25, // stage changes cost 21 and 31 ticks of mining (float plus walk)
		754.0 / 15, // mean of the 15 fragments in trace 2 (gold 5, mithril 2, adamantite 4, runite 4)
		1320.0 / 15, // their base XP: 40, 60, 100 and 150 each
		1.025, // prospector outfit: 41 XP for a gold fragment listed at 40
		concat(UvmTimes.OPTIONS, TRACE_2_TRIPS));

	private static List<TripOption> concat(List<TripOption> a, List<TripOption> b)
	{
		List<TripOption> all = new ArrayList<>(a);
		all.addAll(b);
		return all;
	}

	final double ticksPerHit;
	final int transitionTicks;
	final double fragmentPoints;
	final double fragmentXp;
	final double xpMultiplier;
	final List<TripOption> trips;

	/**
	 * @param ticksPerHit     average ticks per successful hit while mining
	 * @param transitionTicks mining time lost when a stage breaks and the player walks to the next
	 * @param fragmentPoints  mean points of an ore fragment at this Mining level
	 * @param fragmentXp      mean base XP of an ore fragment
	 * @param xpMultiplier    1 plus any XP bonus (prospector outfit 1.025), applied to all Mining XP
	 * @param trips           the trips the player can make, with their timings; must include an exit
	 */
	public PlayerModel(double ticksPerHit, int transitionTicks, double fragmentPoints, double fragmentXp,
		double xpMultiplier, List<TripOption> trips)
	{
		if (ticksPerHit < 1 || transitionTicks < 0 || trips.stream().noneMatch(t -> t.anchor == TripOption.Anchor.EXIT))
		{
			throw new IllegalArgumentException("bad player model");
		}
		this.ticksPerHit = ticksPerHit;
		this.transitionTicks = transitionTicks;
		this.fragmentPoints = fragmentPoints;
		this.fragmentXp = fragmentXp;
		this.xpMultiplier = xpMultiplier;
		this.trips = Collections.unmodifiableList(trips);
	}

	/** The quickest way out. */
	TripOption fastestExit()
	{
		TripOption best = null;
		for (TripOption t : trips)
		{
			if (t.anchor == TripOption.Anchor.EXIT && (best == null || t.total < best.total))
			{
				best = t;
			}
		}
		return best;
	}

	/** Expected points per hit on boulder stage {@code stage} (1-5). */
	double pointsPerHit(int stage)
	{
		double f = Rewards.FRAGMENT_CHANCE[stage - 1];
		return (1 - f) * Rewards.CHIP_POINTS + f * fragmentPoints;
	}

	/** Expected XP per hit on stage {@code stage}, bonus included. */
	double xpPerHit(int stage)
	{
		double f = Rewards.FRAGMENT_CHANCE[stage - 1];
		return ((1 - f) * Rewards.CHIP_XP + f * fragmentXp) * xpMultiplier;
	}
}
