package com.volcanicminemdp.engine;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class SecondHalfTest
{
	@Test
	public void boulderProgressRoundTrips()
	{
		assertEquals(225, SecondHalf.totalHits());
		assertArrayEquals(new int[]{1, 41}, SecondHalf.boulderAt(0));
		assertArrayEquals(new int[]{2, 41}, SecondHalf.boulderAt(41));
		assertArrayEquals(new int[]{3, 26}, SecondHalf.boulderAt(97));
		assertArrayEquals(new int[]{6, 0}, SecondHalf.boulderAt(225));
		for (int h = 0; h <= 225; h++)
		{
			int[] b = SecondHalf.boulderAt(h);
			assertEquals(h, SecondHalf.hitsDone(b[0], b[1]), 1e-9);
		}
	}

	@Test
	public void theTableIsBuiltAndMakesSense()
	{
		SecondHalf t = SecondHalf.of(PlayerModel.TRACE_2);
		assertNotNull("run ./gradlew buildSecondHalf", t);
		// More stability, more progress and fewer flips used are each worth more (or no less).
		assertTrue(t.at(90, 100, 2)[0] >= t.at(30, 100, 2)[0]);
		assertTrue(t.at(70, 150, 2)[0] > t.at(70, 50, 2)[0]);
		assertTrue(t.at(70, 100, 0)[0] >= t.at(70, 100, 6)[0]);
		// Between grid points it interpolates.
		double mid = t.at(65, 97.5, 3)[0];
		double lo = Math.min(t.at(60, 90, 2)[0], t.at(70, 105, 4)[0]);
		double hi = Math.max(t.at(60, 90, 2)[0], t.at(70, 105, 4)[0]);
		assertTrue(mid > lo - 1500 && mid < hi + 1500);
	}

	/**
	 * The table is the planner's own second half, and the planner's runs are seeded, so a current
	 * table reproduces exactly. A mismatch means the model, the rules or the planner changed since
	 * it was built: run {@code ./gradlew buildSecondHalf}.
	 */
	@Test
	public void theTableMatchesThePlannerAsItIsNow()
	{
		SecondHalf t = SecondHalf.of(PlayerModel.TRACE_2);
		for (int[] at : new int[][]{{60, 90, 2}, {100, 135, 0}})
		{
			double[] now = SecondHalf.compute(PlayerModel.TRACE_2, Planner.Settings.DEFAULT, at[0], at[1], at[2]);
			assertArrayEquals("stale table at " + at[0] + "/" + at[1] + "/" + at[2] + ": run ./gradlew buildSecondHalf",
				now, t.at(at[0], at[1], at[2]), 1e-3);
		}
	}
}
