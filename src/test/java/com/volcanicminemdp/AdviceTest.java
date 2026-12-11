package com.volcanicminemdp;

import static org.junit.Assert.assertEquals;
import org.junit.Test;

public class AdviceTest
{
	private static final int A = 1;
	private static final int B = 2;

	@Test
	public void aFixAfterACheckNamesItsOneAction()
	{
		// A blocked chamber's vent rises: the fix is to unblock it, if it reads over 60.
		assertEquals("start: check A, unblock A if over 60, check B", Advice.brief("start: check A, fix A, check B", new int[]{A}));
		// An open one's falls: block it if it reads under 40.
		// No "rock": the player knows a block needs one.
		assertEquals("start: check A, block A if under 40, check B", Advice.brief("start: rock, check A, fix A, check B (measured)", new int[]{0}));
		assertEquals("check B, check C, unblock B if over 60, return",
			Advice.brief("from stage 3: check B, check C, fix B, return (from the measured)", new int[]{B}));
		// Flips for points first, then the fix from where they leave the chamber.
		assertEquals("check B, check C, block B, unblock B if over 60, block C if under 40, return",
			Advice.brief("from stage 3: check B, check C, block B, unblock B, block C, return (measured)", new int[]{0}));
		assertEquals("when stage 4 is done: check B, block B if under 40", Advice.brief("after stage 4: check B, fix B on the way", new int[]{0}));
		// Without the chambers' status.
		assertEquals("start: check A, fix A unless 40-60, check B", Advice.brief("start: check A, fix A, check B"));
		// Unchecked: flips for points, made either way.
		assertEquals("when stage 3 is done: flip B (x2)", Advice.brief("after stage 3: rock, block B, unblock B on the way (from the measured)", new int[]{0}));
		assertEquals("when stage 3 is done: flip B (x4)", Advice.brief("after stage 3: rock, block, unblock, block, unblock B on the way (measured)", new int[]{B}));
		assertEquals("when stage 4 is done: flip B (x4)", Advice.brief("after stage 4: flip B (x4) on the way (measured)", new int[]{0}));
		// A vent seen this half is not checked again, and its fix is then a plain change.
		assertEquals("when stage 4 is done: block B", Advice.brief("after stage 4: check B, fix B on the way", new int[]{0, -1, 45, -1, -1}));
		assertEquals("when stage 3 is done: check C", Advice.brief("after stage 3: check B and C on the way (from game 4's legs)", new int[]{0, -1, 70, -1, -1}));
		// A plain change names its action; away from 50 it is a flip for points.
		assertEquals("unblock A and return", Advice.brief("from stage 1: fix A and return", new int[]{A}));
		// B at 59 and open: blocking it now drives it away from 50, for points ...
		assertEquals("block B and return (for points)", Advice.brief("from stage 4: fix B and return", new int[]{0, -1, 59, -1, 0}));
		// ... but eleven moves on it will be under 50, and blocking it then is a fix.
		assertEquals("block B and return", Advice.brief("from stage 4: fix B and return", new int[]{0, -1, 59, -1, 11}));
		// The trip's time unknown: no judgement.
		assertEquals("block B and return", Advice.brief("from stage 4: fix B and return", new int[]{0, -1, 59, -1, -1}));
		assertEquals("fix A and return", Advice.brief("from stage 1: fix A and return"));
	}
}
