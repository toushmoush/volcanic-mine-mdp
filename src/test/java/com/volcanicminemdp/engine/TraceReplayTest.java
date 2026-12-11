package com.volcanicminemdp.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;

/** The simulator must reproduce every logged vent value and stability update in recorded games. */
public class TraceReplayTest
{
	@Test
	public void secondGameReplaysExactly() throws Exception
	{
		TraceReplay r = TraceReplay.load("/20261211T023317Z.tsv").run();

		assertEquals(104, r.t0);
		assertEquals(Collections.emptyList(), r.mismatches);
		assertEquals(Arrays.asList(190, 250, 310, 325, 820), r.eventTicks);
		assertTrue("vent checks: " + r.ventComparisons, r.ventComparisons > 1500);
		assertTrue("stability checks: " + r.stabilityComparisons, r.stabilityComparisons >= 25);
	}

	@Test
	public void firstGameFirstHalfReplaysExactlyWithInferredVents() throws Exception
	{
		// B and C were unchecked at tick 292; check_2026-12-10-solo-1.py pins them to 44 (frozen
		// while A was in band) and 38 (or 39) from the stability updates.
		TraceReplay r = TraceReplay.load("/2026-12-10-solo-1.txt")
			.assume(292, "ventB", 44)
			.assume(292, "ventC", 38)
			.run();

		assertEquals(242, r.t0);
		assertEquals(Collections.emptyList(), r.mismatches);
		assertEquals(Arrays.asList(130, 340, 370, 460), r.eventTicks);
		assertTrue("stability checks: " + r.stabilityComparisons, r.stabilityComparisons >= 18);
	}
}
