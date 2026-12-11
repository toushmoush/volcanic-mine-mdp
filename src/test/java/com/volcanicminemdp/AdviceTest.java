package com.volcanicminemdp;

import com.volcanicminemdp.engine.TripOption;
import com.volcanicminemdp.engine.TripOption.Anchor;
import com.volcanicminemdp.engine.TripOption.Kind;
import static org.junit.Assert.assertEquals;
import org.junit.Test;

public class AdviceTest
{
	private static final int A = 0;
	private static final int B = 1;
	private static final int C = 2;
	private static final boolean[] NONE_KNOWN = new boolean[3];
	private static final int[] NONE_SEEN = {-1, -1, -1};

	/** A trip whose stops alternate kind and vent: trip(START, 0, CHECK, A, TOGGLE, A). */
	private static TripOption trip(Anchor anchor, int stage, Object... stops)
	{
		int n = stops.length / 2;
		Kind[] kinds = new Kind[n];
		int[] targets = new int[n];
		double[] offsets = new double[n];
		for (int i = 0; i < n; i++)
		{
			kinds[i] = (Kind) stops[2 * i];
			targets[i] = (Integer) stops[2 * i + 1];
			offsets[i] = i;
		}
		return new TripOption("test", anchor, stage, 10, 0, kinds, targets, offsets);
	}

	private static Advice.Wording wording(int chambers)
	{
		return new Advice.Wording(chambers, NONE_KNOWN, NONE_SEEN, 100);
	}

	@Test
	public void aFixAfterACheckNamesItsOneAction()
	{
		TripOption start = trip(Anchor.START, 0, Kind.CHECK, A, Kind.TOGGLE, A, Kind.CHECK, B);
		boolean[] fixIfNeeded = {false, true, false};
		// A blocked chamber's vent rises: the fix is to unblock it, if it reads over 60.
		assertEquals("start: check A, unblock A if over 60, check B", Advice.describe(start, null, fixIfNeeded, wording(1 << A)));
		// An open one's falls: block it if it reads under 40.
		assertEquals("start: check A, block A if under 40, check B", Advice.describe(start, null, fixIfNeeded, wording(0)));
		// Checks in a row read as one; an AT trip returns.
		TripOption fromFour = trip(Anchor.AT, 4, Kind.CHECK, B, Kind.CHECK, C, Kind.TOGGLE, B);
		assertEquals("check B and C, unblock B if over 60, return",
			Advice.describe(fromFour, null, new boolean[]{false, false, true}, wording(1 << B)));
	}

	@Test
	public void plainChangesNameTheirActionAndRunsReadAsFlips()
	{
		TripOption flips = trip(Anchor.AFTER, 3, Kind.TOGGLE, B, Kind.TOGGLE, B, Kind.TOGGLE, B, Kind.TOGGLE, B);
		assertEquals("when stage 3 is done: flip B (x4)", Advice.describe(flips, null, null, wording(0)));
		// A flip for points first, then the fix from where it leaves the chamber.
		TripOption both = trip(Anchor.AT, 3, Kind.CHECK, B, Kind.TOGGLE, B, Kind.TOGGLE, B);
		assertEquals("check B, block B, unblock B if over 60, return",
			Advice.describe(both, null, new boolean[]{false, false, true}, wording(0)));
		// The chambers carry from one trip to the next.
		Advice.Wording w = wording(0);
		TripOption fixB = trip(Anchor.AT, 4, Kind.TOGGLE, B);
		assertEquals("block B and return", Advice.describe(fixB, null, null, w));
		assertEquals("unblock B and return", Advice.describe(fixB, null, null, w));
	}

	@Test
	public void aChangeThatDrivesASeenVentAwayFromFiftyIsForPoints()
	{
		TripOption fixB = trip(Anchor.AT, 4, Kind.TOGGLE, B);
		// B at 59 and open: blocking it now drives it away from 50 ...
		assertEquals("block B (for points) and return",
			Advice.describe(fixB, new int[]{100}, null, new Advice.Wording(0, new boolean[]{false, true, false}, new int[]{-1, 59, -1}, 100)));
		// ... but eleven moves on it will be under 50, and blocking it then is a fix.
		assertEquals("block B and return",
			Advice.describe(fixB, new int[]{210}, null, new Advice.Wording(0, new boolean[]{false, true, false}, new int[]{-1, 59, -1}, 100)));
	}

	@Test
	public void knownVentsAndStopsAlreadyMadeAreLeftOut()
	{
		// B seen this half: not checked again, and the fix is a plain change.
		TripOption checkFix = trip(Anchor.AFTER, 4, Kind.CHECK, B, Kind.TOGGLE, B);
		assertEquals("when stage 4 is done: block B",
			Advice.describe(checkFix, null, null, new Advice.Wording(0, new boolean[]{false, true, false}, new int[]{-1, 45, -1}, 100)));
		// A start trip planned after the game began: stops behind the player are gone.
		TripOption start = trip(Anchor.START, 0, Kind.CHECK, A, Kind.TOGGLE, A, Kind.CHECK, B);
		assertEquals("start: check B", Advice.describe(start, new int[]{-1, -1, 60}, null, wording(0)));
	}

	@Test
	public void exitsAndDecisionsRead()
	{
		assertEquals("leave", Advice.describeExit(trip(Anchor.EXIT, 0)));
		assertEquals("leave, checking B and C", Advice.describeExit(trip(Anchor.EXIT, 0, Kind.CHECK, B, Kind.CHECK, C)));
		assertEquals("when stage 4 is done: flip B (x6); leave",
			Advice.tidy("after stage 4: flip B (x6) on the way (measured); leave"));
		assertEquals("when stage 3 is done: block, unblock B; leave",
			Advice.tidy("after stage 3: rock, block, unblock B on the way (from the measured); leave"));
		assertEquals("fix C and return; leave", Advice.tidy("from stage 4: fix C and return (from game 6's legs); leave"));
	}
}
