package com.volcanicminemdp.engine;

import static com.volcanicminemdp.engine.TripOption.Anchor.AFTER;
import static com.volcanicminemdp.engine.TripOption.Anchor.AT;
import static com.volcanicminemdp.engine.TripOption.Anchor.EXIT;
import static com.volcanicminemdp.engine.TripOption.Anchor.START;
import static com.volcanicminemdp.engine.TripOption.Kind.CHECK;
import static com.volcanicminemdp.engine.TripOption.Kind.TOGGLE;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Trip times from masterByro's hand-written notes ({@code times.txt} in masterByro/volcanicMine,
 * commit f940883, Sept-Oct 2026), which UVM's solo guide also copies. Ticks; "ttf" there is the
 * offset to the fix. A fix is the notes' average of blocking and unblocking, and an unblock
 * averages 3.44 ticks, failed swings included. One player's estimates with no method recorded and
 * some arithmetic slips: a prior until the user's own trips are measured.
 *
 * <p>Where the notes give a total but no fix offset, the offset here is the sum of the legs before
 * the fix, and is marked as derived.
 */
public final class UvmTimes
{
	private static final int A = 0;
	private static final int B = 1;
	private static final int C = 2;

	/** Direct moves between stages when nothing else is done, from the notes' engine. */
	public static final double START_TO_B1 = 20;
	public static final double B1_TO_B2 = 15;
	public static final double B2_TO_B3 = 18;
	public static final double B3_TO_B4 = 26;
	/** The notes' own legs for B4 to B5 (their engine uses 28). */
	public static final double B4_TO_B5 = 26;

	public static final List<TripOption> OPTIONS = Collections.unmodifiableList(Arrays.asList(
		// Game start, from the west stairs. "W stair, B vent, B1: =27+1+3=31t".
		trip("start: check B on the way", START, 0, 31, START_TO_B1, stop(CHECK, B, 28)),
		// "W Stair,A,B,B1 (no fix): =31+1+19+1+3=55t".
		trip("start: check A and B on the way", START, 0, 55, START_TO_B1, stop(CHECK, A, 32), stop(CHECK, B, 52)),
		// "+= fix: 19.72"; the fix sits after the A check and the 10-tick walk to the chamber (derived).
		trip("start: check A, fix A, check B", START, 0, 74.72, START_TO_B1,
			stop(CHECK, A, 32), stop(TOGGLE, A, 44.72), stop(CHECK, B, 71.72)),

		// "AT B1": out from stage 1 and back.
		// Checks, from the notes' legs (derived): "B vent to B1: 3t", "A vent to B vent: 19t",
		// "interact vent: 1t"; C vent about 17 from stage 1 ("B1,C,B,B2 =15+2+1+...").
		trip("from stage 1: check B and return", AT, 1, 7, 0, stop(CHECK, B, 4)),
		trip("from stage 1: check A and return", AT, 1, 45, 0, stop(CHECK, A, 23)),
		trip("from stage 1: check B, check A, return", AT, 1, 46, 0, stop(CHECK, B, 4), stop(CHECK, A, 24)),
		trip("from stage 1: check C and return", AT, 1, 35, 0, stop(CHECK, C, 18)),
		trip("from stage 1: fix A and return", AT, 1, 58, 0, stop(TOGGLE, A, 32)),
		trip("from stage 1: fix B and return", AT, 1, 69.22, 0, stop(TOGGLE, B, 47.22)),
		trip("from stage 1: fix C and return", AT, 1, 72.22, 0, stop(TOGGLE, C, 43.22)),
		trip("from stage 1: fix C, fix B, return", AT, 1, 103.44, 0, stop(TOGGLE, C, 43.22), stop(TOGGLE, B, 69.44)),
		// "AB fix: =102-17+22=107"; offsets as UVM's guide uses them.
		trip("from stage 1: fix A, fix B, return", AT, 1, 107, 0, stop(TOGGLE, A, 44.22), stop(TOGGLE, B, 73.94)),

		// "TO B2": instead of walking from stage 1 to stage 2.
		trip("after stage 1: fix A on the way", AFTER, 1, 61.72, B1_TO_B2, stop(TOGGLE, A, 44.22)),
		trip("after stage 1: fix B on the way", AFTER, 1, 75.22, B1_TO_B2, stop(TOGGLE, B, 47.22)),
		trip("after stage 1: fix A and B on the way", AFTER, 1, 102, B1_TO_B2, stop(TOGGLE, A, 44.22), stop(TOGGLE, B, 73.94)),
		trip("after stage 1: fix C and B on the way", AFTER, 1, 101.44, B1_TO_B2, stop(TOGGLE, C, 44.22), stop(TOGGLE, B, 80.44)),

		// "AT B2".
		trip("from stage 2: fix A and return", AT, 2, 49.72, 0, stop(TOGGLE, A, 32.2)),
		trip("from stage 2: fix B and return", AT, 2, 61.22, 0, stop(TOGGLE, B, 33.2)),
		trip("from stage 2: fix A, fix B, return", AT, 2, 87.94, 0, stop(TOGGLE, A, 29.2), stop(TOGGLE, B, 57.4)),

		// "TO B3".
		trip("after stage 2: fix A on the way", AFTER, 2, 44.72, B2_TO_B3, stop(TOGGLE, A, 32.2)),
		trip("after stage 2: fix B on the way", AFTER, 2, 54.22, B2_TO_B3, stop(TOGGLE, B, 33.2)),
		trip("after stage 2: fix A and B on the way", AFTER, 2, 80.94, B2_TO_B3, stop(TOGGLE, A, 29.2), stop(TOGGLE, B, 57.4)),

		// "AT B3".
		trip("from stage 3: fix A and return", AT, 3, 35.72, 0, stop(TOGGLE, A, 21.2)),
		// Not in the notes: a guess from trace 2, where the user reached the B vent 39 ticks after
		// leaving stage 3 and C 15 later ("B->C: 12"), assuming the walk back is as long.
		trip("from stage 3: check B and return (guess)", AT, 3, 79, 0, stop(CHECK, B, 39)),
		trip("from stage 3: check B, check C, return (guess)", AT, 3, 92, 0, stop(CHECK, B, 39), stop(CHECK, C, 53)),

		// "TO B4": "B3,A,B4 (no fix) 69, fix += 5.72, path -= 9"; the fix after 5+12+2+8 ticks (derived).
		trip("after stage 3: fix A on the way", AFTER, 3, 65.72, B3_TO_B4, stop(TOGGLE, A, 31.72)),

		// "TO B4", checking A: "B3,A,B4 (no fix): =5+12+2+8+5+1+8+13+10+5=69", "path -= 9" (derived).
		trip("after stage 3: check A on the way", AFTER, 3, 60, B3_TO_B4, stop(CHECK, A, 32)),

		// "AT B4": "C fix (and back to NW of gas): 39t"; "B4->C:20", C fix offset 7 (derived).
		// Checks from the legs: "B4->B:23", "B4->C:20", "C->B: 14" (derived).
		trip("from stage 4: check B and return", AT, 4, 47, 0, stop(CHECK, B, 24)),
		trip("from stage 4: check C and return", AT, 4, 41, 0, stop(CHECK, C, 21)),
		trip("from stage 4: check C, check B, return", AT, 4, 59, 0, stop(CHECK, C, 21), stop(CHECK, B, 36)),
		trip("from stage 4: fix C and return", AT, 4, 39, 0, stop(TOGGLE, C, 27)),

		// "TO B5": "B4-B-B5=35", "B4-C-B-B5=47" (B and C here are the vents).
		trip("after stage 4: check B on the way", AFTER, 4, 35, B4_TO_B5, stop(CHECK, B, 24)),
		trip("after stage 4: check C and B on the way", AFTER, 4, 47, B4_TO_B5, stop(CHECK, C, 21), stop(CHECK, B, 36)),
		// "B4->B:23", "B->Bfix = 14", "Bfix = 3.72", "Bfix-> B5:22" (derived).
		trip("after stage 4: check B, fix B on the way", AFTER, 4, 63.72, B4_TO_B5,
			stop(CHECK, B, 24), stop(TOGGLE, B, 41.72)),

		// Leaving: "B5,EStair: 29", "click on stairs, to rope anim: 20 ticks"; "B5,B,EStair: 38" and
		// "B5,B,C,EStair: 50", the checks after their legs (derived).
		trip("leave", EXIT, 0, 49, 0),
		trip("leave, checking B", EXIT, 0, 58, 0, stop(CHECK, B, 14)),
		trip("leave, checking B and C", EXIT, 0, 70, 0, stop(CHECK, B, 14), stop(CHECK, C, 28))));

	private UvmTimes()
	{
	}

	private static Object[] stop(TripOption.Kind kind, int target, double offset)
	{
		return new Object[]{kind, target, offset};
	}

	private static TripOption trip(String name, TripOption.Anchor anchor, int stage, double total, double direct, Object[]... stops)
	{
		TripOption.Kind[] kinds = new TripOption.Kind[stops.length];
		int[] targets = new int[stops.length];
		double[] offsets = new double[stops.length];
		for (int i = 0; i < stops.length; i++)
		{
			kinds[i] = (TripOption.Kind) stops[i][0];
			targets[i] = (Integer) stops[i][1];
			offsets[i] = (Double) stops[i][2];
		}
		return new TripOption(name, anchor, stage, total, direct, kinds, targets, offsets);
	}

	/** The plain exit: the time it takes to get out of the mine from the boulder. */
	public static TripOption plainExit()
	{
		return OPTIONS.get(OPTIONS.size() - 3);
	}
}
