package com.volcanicminemdp.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MineRulesTest
{
	@Test
	public void scoreIsCeilingOfSixteenFiftiethsOfCloseness()
	{
		assertEquals(16, MineRules.score(50));
		assertEquals(0, MineRules.score(0));
		assertEquals(0, MineRules.score(100));
		assertEquals(1, MineRules.score(1));
		assertEquals(15, MineRules.score(44)); // 14.08 rounds up
		assertEquals(11, MineRules.score(66)); // same as 34
		assertEquals(11, MineRules.score(34));
		assertEquals(13, MineRules.score(38)); // 12.16 rounds up
	}

	@Test
	public void stabilityChangeRangesFromMinus25ToPlus23()
	{
		assertEquals(-25, MineRules.stabilityChange(0, 100, 0));
		assertEquals(23, MineRules.stabilityChange(50, 50, 50));
		// Trace 1, tick 742: A=66, B=34, C=0 gave -3.
		assertEquals(-3, MineRules.stabilityChange(66, 34, 0));
	}

	@Test
	public void driftIsTwoOutsideTheBandAndOneInside()
	{
		assertEquals(62, MineRules.drift(60, true, 0));
		assertEquals(60, MineRules.drift(59, true, 0));
		assertEquals(40, MineRules.drift(41, false, 0));
		assertEquals(38, MineRules.drift(40, false, 0));
	}

	@Test
	public void slowdownsStackDownToZero()
	{
		assertEquals(41, MineRules.drift(40, true, 1));
		assertEquals(44, MineRules.drift(44, false, 1));
		assertEquals(40, MineRules.drift(40, false, 2));
		assertEquals(44, MineRules.drift(44, false, 2));
	}

	@Test
	public void driftClampsToTheVentRange()
	{
		assertEquals(0, MineRules.drift(1, false, 0));
		assertEquals(100, MineRules.drift(99, true, 0));
		assertEquals(0, MineRules.drift(0, false, 0));
	}

	@Test
	public void scheduleMatchesTheTraces()
	{
		assertTrue(MineRules.isMoveTick(10));
		assertFalse(MineRules.isMoveTick(500));
		assertTrue(MineRules.isMoveTick(940));
		assertFalse(MineRules.isMoveTick(950));

		assertTrue(MineRules.isUpdateTick(25));
		assertTrue(MineRules.isUpdateTick(500));
		assertTrue(MineRules.isUpdateTick(925));
		assertFalse(MineRules.isUpdateTick(950));

		// Events observed at elapsed 130, 190, 250, 310, 325, 340, 370, 460, 820, and earthquake
		// messages at 145, 265, 415, 895.
		for (int t : new int[]{130, 145, 190, 250, 265, 310, 325, 340, 370, 415, 460, 820, 895})
		{
			assertTrue("tick " + t, MineRules.isEventTick(t));
		}
		assertFalse(MineRules.isEventTick(20));
		assertFalse(MineRules.isEventTick(30));
		assertFalse(MineRules.isEventTick(500));
	}
}
