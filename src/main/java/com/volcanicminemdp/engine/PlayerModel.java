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
	 * Trips measured from the user's own traces. Game 2, stage 3 to 4 (stage 3 finished at e=779): rock at
	 * +11, block B +15, unblock +18, block +19, mining stage 4 from +31, about what a bare stage
	 * change costs. Direct is the notes' 26 so that the extra matches the measured transition.
	 */
	private static final List<TripOption> MEASURED = java.util.Arrays.asList(
		new TripOption("after stage 3: rock, block B, unblock B, block B on the way (measured)",
			TripOption.Anchor.AFTER, 3, 32, 26,
			new TripOption.Kind[]{TripOption.Kind.TOGGLE, TripOption.Kind.TOGGLE, TripOption.Kind.TOGGLE},
			new int[]{1, 1, 1}, new double[]{15, 18, 19}),
		new TripOption("after stage 3: rock, block B, unblock B on the way (from the measured)",
			TripOption.Anchor.AFTER, 3, 31, 26,
			new TripOption.Kind[]{TripOption.Kind.TOGGLE, TripOption.Kind.TOGGLE},
			new int[]{1, 1}, new double[]{15, 18}),
		// The user's standard opening, game 3: down the west stairs, a rock from the pile by chamber
		// A (with a water throw on the way), south A seen at +40, south B at +61, first swing at
		// stage 1 at +67. Direct is the notes' "W stair, B1: 20t".
		new TripOption("start: rock, check A, check B (measured)",
			TripOption.Anchor.START, 0, 67, 20,
			new TripOption.Kind[]{TripOption.Kind.CHECK, TripOption.Kind.CHECK},
			new int[]{0, 1}, new double[]{40, 61}),
		// Game 4: the same, but straight back from south A to unblock chamber A (+52), south B at
		// +80, first swing at stage 1 at +85.
		new TripOption("start: rock, check A, fix A, check B (measured)",
			TripOption.Anchor.START, 0, 85, 20,
			new TripOption.Kind[]{TripOption.Kind.CHECK, TripOption.Kind.TOGGLE, TripOption.Kind.CHECK},
			new int[]{0, 0, 1}, new double[]{40, 52, 80}),
		// Game 4, from stage 3 mid-stage (left at e=476): north B seen at +38, north C at +52, a rock
		// from the pile by chamber B on the way back (+69), swinging at stage 3 again at +81.
		// Game 6 (traces/20261211T170011Z.tsv), from the last chip to the next: from stage 3 out to
		// north B (+39) and C (+54), chamber B blocked and cleared for two flips with a rock carried
		// from stage 1 (+68, +75), C blocked (+106), chipping again at +121.
		new TripOption("from stage 3: check B, check C, block B, unblock B, block C, return (measured)",
			TripOption.Anchor.AT, 3, 121, 0,
			new TripOption.Kind[]{TripOption.Kind.CHECK, TripOption.Kind.CHECK, TripOption.Kind.TOGGLE, TripOption.Kind.TOGGLE, TripOption.Kind.TOGGLE},
			new int[]{1, 2, 1, 1, 2}, new double[]{39, 54, 68, 75, 106}),
		// The same without the two flips of B (7 ticks).
		new TripOption("from stage 3: check B, check C, block C, return (from the measured)",
			TripOption.Anchor.AT, 3, 114, 0,
			new TripOption.Kind[]{TripOption.Kind.CHECK, TripOption.Kind.CHECK, TripOption.Kind.TOGGLE},
			new int[]{1, 2, 2}, new double[]{39, 54, 99}),
		// "Check B and C, fix only B" (the user), from game 6's legs: back from chamber B to stage 3
		// about as from the rock pile in game 4 (+81 with a rock), and stage 4's spot is beside it.
		new TripOption("from stage 3: check B, check C, fix B, return (from the measured)",
			TripOption.Anchor.AT, 3, 85, 0,
			new TripOption.Kind[]{TripOption.Kind.CHECK, TripOption.Kind.CHECK, TripOption.Kind.TOGGLE}, new int[]{1, 2, 1}, new double[]{39, 54, 68}),
		new TripOption("from stage 4: check B, check C, fix B, return (from the measured)",
			TripOption.Anchor.AT, 4, 65, 0,
			new TripOption.Kind[]{TripOption.Kind.CHECK, TripOption.Kind.CHECK, TripOption.Kind.TOGGLE}, new int[]{1, 2, 1}, new double[]{27, 43, 61}),
		// Fixing B alone once it is known: from stage 3 to chamber B and back; from stage 4, beside it.
		new TripOption("from stage 3: fix B and return (from game 6's legs)",
			TripOption.Anchor.AT, 3, 25, 0, new TripOption.Kind[]{TripOption.Kind.TOGGLE}, new int[]{1}, new double[]{12}),
		// Fixing C, or B and C, once known: the same legs as the rescue table (Planner.RESCUE).
		new TripOption("from stage 3: fix C and return (from game 6's legs)",
			TripOption.Anchor.AT, 3, 55, 0, new TripOption.Kind[]{TripOption.Kind.TOGGLE}, new int[]{2}, new double[]{41}),
		new TripOption("from stage 3: fix B, fix C, return (from game 6's legs)",
			TripOption.Anchor.AT, 3, 58, 0, new TripOption.Kind[]{TripOption.Kind.TOGGLE, TripOption.Kind.TOGGLE},
			new int[]{1, 2}, new double[]{12, 41}),
		new TripOption("from stage 4: fix C and return (from game 6's legs)",
			TripOption.Anchor.AT, 4, 57, 0, new TripOption.Kind[]{TripOption.Kind.TOGGLE}, new int[]{2}, new double[]{36}),
		new TripOption("from stage 4: fix B, fix C, return (from game 6's legs)",
			TripOption.Anchor.AT, 4, 60, 0, new TripOption.Kind[]{TripOption.Kind.TOGGLE, TripOption.Kind.TOGGLE},
			new int[]{1, 2}, new double[]{4, 36}),
		// Game 6 from stage 4: north B (+27), north C (+43), a rock and B blocked (+61), C cleared
		// (+91), chipping again at +112.
		new TripOption("from stage 4: check B, check C, block B, unblock C, return (measured)",
			TripOption.Anchor.AT, 4, 112, 0,
			new TripOption.Kind[]{TripOption.Kind.CHECK, TripOption.Kind.CHECK, TripOption.Kind.TOGGLE, TripOption.Kind.TOGGLE},
			new int[]{1, 2, 1, 2}, new double[]{27, 43, 61, 91}),
		// Game 6 from stage 1: chamber B cleared (+55) and a rock taken, chipping again at +94 (the
		// notes have 69 for the fix alone).
		new TripOption("from stage 1: unblock B, take a rock, return (measured)",
			TripOption.Anchor.AT, 1, 94, 0,
			new TripOption.Kind[]{TripOption.Kind.TOGGLE}, new int[]{1}, new double[]{55}),
		new TripOption("from stage 3: check B, check C, return (measured)",
			TripOption.Anchor.AT, 3, 81, 0,
			new TripOption.Kind[]{TripOption.Kind.CHECK, TripOption.Kind.CHECK},
			new int[]{1, 2}, new double[]{38, 52}),
		// B alone, from the same legs: 38 there and about as long back.
		new TripOption("from stage 3: check B and return (from game 4's legs)",
			TripOption.Anchor.AT, 3, 76, 0,
			new TripOption.Kind[]{TripOption.Kind.CHECK},
			new int[]{1}, new double[]{38}),
		// On the way from stage 3 to 4, from the same legs: stage 3 to north B 38, to north C 14,
		// then C to chamber B's rock pile 17 and on to stage 4's boulder and swinging about 3.
		// The user's usual way to check after the re-roll when the boulder is about to move.
		new TripOption("after stage 3: check B and C on the way (from game 4's legs)",
			TripOption.Anchor.AFTER, 3, 72, UvmTimes.B3_TO_B4,
			new TripOption.Kind[]{TripOption.Kind.CHECK, TripOption.Kind.CHECK},
			new int[]{1, 2}, new double[]{38, 52}),
		// Game 4, stage 3 to 4 (stage 3's last chip at e=591): rock +13, block B +16, unblock +19,
		// block +20, unblock +23, first swing at stage 4 +32; four flips for a plain change's time.
		new TripOption("after stage 3: rock, block, unblock, block, unblock B on the way (measured)",
			TripOption.Anchor.AFTER, 3, 32, 26,
			new TripOption.Kind[]{TripOption.Kind.TOGGLE, TripOption.Kind.TOGGLE, TripOption.Kind.TOGGLE, TripOption.Kind.TOGGLE},
			new int[]{1, 1, 1, 1}, new double[]{16, 19, 20, 23}));

	// Flips of B on the stage 4 to 5 change, last chip to first (games 8-11): bare 38 ticks
	// (games 4, 7); with a rock already in hand, 4 flips 44-45 (games 9, 11: B changed at +3,
	// +6, +7, +15 and +3, +9, +10, +16); with a rock taken at +5, 6 flips 51 (games 8, 10). One
	// rock serves every flip: clearing the blockage gives it back. Read as extras over the bare
	// change on the notes' 26; 1, 2, 3 and 5 flips are interpolated.
	// Mid-stage 4, beside chamber B, with a rock in hand: fixing B alone is 6 (game 6's legs);
	// each further flip about 1-3, as on the float. Estimated, not yet walked as a trip.
	static final List<TripOption> TRACE_2_TRIPS = Collections.unmodifiableList(concat(concat(MEASURED,
		flipsB(TripOption.Anchor.AFTER, 4, UvmTimes.B4_TO_B5, new double[]{2, 4, 5, 7, 10, 13},
			new double[]{3, 6, 7, 15, 17, 20})),
		flipsB(TripOption.Anchor.AT, 4, 0, new double[]{6, 9, 10, 13}, new double[]{4, 7, 8, 11})));

	/**
	 * Flipping B {@code n} times, for n = 1 up to the number of extras: {@code extra[n - 1]} ticks
	 * over {@code direct}, the k-th flip at {@code at[k]}.
	 */
	private static List<TripOption> flipsB(TripOption.Anchor anchor, int stage, double direct, double[] extra, double[] at)
	{
		List<TripOption> out = new java.util.ArrayList<>();
		for (int n = 1; n <= extra.length; n++)
		{
			TripOption.Kind[] kinds = new TripOption.Kind[n];
			int[] targets = new int[n];
			java.util.Arrays.fill(kinds, TripOption.Kind.TOGGLE);
			java.util.Arrays.fill(targets, 1);
			String what = n == 1 ? "fix B" : "flip B (x" + n + ")";
			String name = anchor == TripOption.Anchor.AFTER ? "after stage " + stage + ": " + what + " on the way (measured)"
				: "from stage " + stage + ": " + what + " and return (estimated)";
			out.add(new TripOption(name, anchor, stage, direct + extra[n - 1], direct, kinds, targets, java.util.Arrays.copyOf(at, n)));
		}
		return out;
	}

	/**
	 * The user's setup from trace 2 (89 Mining, dragon pickaxe, prospector outfit), with trip times
	 * from masterByro's notes ({@link UvmTimes}) plus the user's measured ones, until more are measured.
	 */
	public static final PlayerModel TRACE_2 = new PlayerModel(
		3.15, // 1,377 gaps of at most 12 ticks between hits in games 4 and 6-11 (113/41 = 2.76
		// uninterrupted, which had stage 3 done well before 5:00; it ends at 491-594 in play)
		25, // stage changes cost 21 and 31 ticks of mining (float plus walk)
		754.0 / 15, // mean of the 15 fragments in trace 2 (gold 5, mithril 2, adamantite 4, runite 4)
		1320.0 / 15, // their base XP: 40, 60, 100 and 150 each
		1.025, // prospector outfit: 41 XP for a gold fragment listed at 40
		concat(UvmTimes.OPTIONS, TRACE_2_TRIPS),
		// Out by the plain exit, from each stage's boulder: to the stairs (mid-map, level with
		// stage 3), then about 20 ticks upstairs to the rope ("click on stairs, to rope anim: 20").
		// Stage 1: game 3, stopped mining at e=97, up the east stairs at 136 after two water throws,
		// at the rope at 154 (the notes' 20 + 20 was 17 short). Stage 4: game 2, stopped at 923, up
		// the stairs at 934, rope at 954. Stage 5: game 4, left at e=938, two water throws, rope at
		// 991 (the notes say 49). Stages 2 and 3: by distance to the stairs (22 and 10 tiles)
		// between the measured 1 (38 tiles) and 4 (13), not walked yet.
		new double[]{0, 57, 40, 29, 31, 53},
		// To stage 5's boulder, where the notes' exits that check vents start: their direct moves.
		new double[]{0,
			UvmTimes.B1_TO_B2 + UvmTimes.B2_TO_B3 + UvmTimes.B3_TO_B4 + UvmTimes.B4_TO_B5,
			UvmTimes.B2_TO_B3 + UvmTimes.B3_TO_B4 + UvmTimes.B4_TO_B5,
			UvmTimes.B3_TO_B4 + UvmTimes.B4_TO_B5,
			UvmTimes.B4_TO_B5,
			0},
		10); // the user's margin on every way out, for misclicks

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
	private final java.util.Map<TripOption, double[]> fixSavings = new java.util.concurrent.ConcurrentHashMap<>();

	/**
	 * The ticks saved by leaving out stop {@code i} of trip {@code o} (a fix), from the menu's same
	 * trip without it ("check A, fix A, check B" against "check A and B"); 0 if there is none.
	 */
	double fixSaving(TripOption o, int i)
	{
		return fixSavings.computeIfAbsent(o, x ->
		{
			double[] out = new double[x.stops()];
			for (int k = 0; k < x.stops(); k++)
			{
				for (TripOption p : trips)
				{
					if (p.anchor == x.anchor && p.stage == x.stage && p.stops() == x.stops() - 1 && p.total < x.total
						&& sameWithout(x, k, p))
					{
						out[k] = Math.max(out[k], x.total - p.total);
					}
				}
			}
			return out;
		})[i];
	}

	private static boolean sameWithout(TripOption x, int k, TripOption p)
	{
		for (int i = 0, j = 0; i < x.stops(); i++)
		{
			if (i == k)
			{
				continue;
			}
			if (x.kinds[i] != p.kinds[j] || x.targets[i] != p.targets[j])
			{
				return false;
			}
			j++;
		}
		return true;
	}
	/** Ticks out by the plain exit from each stage (index 1-5), or null: every exit's own total. */
	private final double[] plainExit;
	/** Ticks from each stage's boulder to stage 5's, where exits that check vents start. */
	private final double[] toLastStage;
	/** Ticks added to every way out, as slack for misclicks. */
	final int exitMargin;

	/** As the full constructor, with every exit taking its own total from wherever the player is. */
	public PlayerModel(double ticksPerHit, int transitionTicks, double fragmentPoints, double fragmentXp,
		double xpMultiplier, List<TripOption> trips)
	{
		this(ticksPerHit, transitionTicks, fragmentPoints, fragmentXp, xpMultiplier, trips, null, null, 0);
	}

	/**
	 * @param ticksPerHit     average ticks per successful hit while mining
	 * @param transitionTicks mining time lost when a stage breaks and the player walks to the next
	 * @param fragmentPoints  mean points of an ore fragment at this Mining level
	 * @param fragmentXp      mean base XP of an ore fragment
	 * @param xpMultiplier    1 plus any XP bonus (prospector outfit 1.025), applied to all Mining XP
	 * @param trips           the trips the player can make, with their timings; must include an exit
	 * @param plainExit       ticks out by the plain exit (no stops) from each stage, index 1-5
	 * @param toLastStage     ticks from each stage's boulder to stage 5's, index 1-5; exits with
	 *                        stops are timed from there, so leaving by one costs this walk first
	 * @param exitMargin      ticks added to every way out, as slack for misclicks
	 */
	public PlayerModel(double ticksPerHit, int transitionTicks, double fragmentPoints, double fragmentXp,
		double xpMultiplier, List<TripOption> trips, double[] plainExit, double[] toLastStage, int exitMargin)
	{
		if (exitMargin < 0)
		{
			throw new IllegalArgumentException("negative exit margin");
		}
		this.exitMargin = exitMargin;
		if ((plainExit == null) != (toLastStage == null)
			|| plainExit != null && (plainExit.length != Rewards.STAGES + 1 || toLastStage.length != Rewards.STAGES + 1))
		{
			throw new IllegalArgumentException("exit times need a value for each stage");
		}
		this.plainExit = plainExit == null ? null : plainExit.clone();
		this.toLastStage = toLastStage == null ? null : toLastStage.clone();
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

	/**
	 * Ticks from leaving the boulder of {@code stage} (6: boulder finished) to being up the rope by
	 * {@code exit}, margin included.
	 */
	double exitTicks(TripOption exit, int stage)
	{
		int k = Math.min(Math.max(stage, 1), Rewards.STAGES);
		if (plainExit == null)
		{
			return exit.total + exitMargin;
		}
		return (exit.stops() == 0 ? plainExit[k] : toLastStage[k] + exit.total) + exitMargin;
	}

	/** Ticks walked before {@code exit}'s own timings start, leaving from {@code stage}. */
	double exitShift(TripOption exit, int stage)
	{
		int k = Math.min(Math.max(stage, 1), Rewards.STAGES);
		return plainExit == null || exit.stops() == 0 ? 0 : toLastStage[k];
	}

	/** The quickest way out from stage 5 (from every stage, every exit with stops is slower still). */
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
