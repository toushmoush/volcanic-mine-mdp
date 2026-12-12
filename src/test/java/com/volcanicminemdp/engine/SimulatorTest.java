package com.volcanicminemdp.engine;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class SimulatorTest
{
	private static MineState run(MineState state, int toElapsed)
	{
		while (state.elapsed() < toElapsed)
		{
			state = Simulator.step(state, false);
		}
		return state;
	}

	@Test
	public void ventsMoveEveryTenTicksAndStabilityEveryTwentyFive()
	{
		MineState s = MineState.start(30, 30, 30, 0);
		s = run(s, 9);
		assertEquals(30, s.ventA());
		s = Simulator.step(s, false);
		assertEquals(28, s.ventA());
		assertEquals(28, s.ventB());
		assertEquals(28, s.ventC());

		s = run(s, 24);
		assertEquals(50, s.stability());
		s = Simulator.step(s, false);
		// At 25 the vents are 26 (two moves): score 9 each, -25 + 27 = +2, plus 1 with no lava beast alive yet (the usual first update).
		assertEquals(53, s.stability());
		s = run(s, 50);
		// At 50 the vents are 20: score 7 each, -25 + 21 = -4, no bonus.
		assertEquals(49, s.stability());
	}

	@Test
	public void firstUpdateMatchesBothRecordedGames()
	{
		// Game 2, elapsed 25: A=43, B=72, C=59 -> formula +12, observed 50 -> 63.
		assertEquals(63, Simulator.step(new MineState(24, 43, 72, 59, MineRules.CHAMBER_B, 50), false).stability());
		// Game 1, elapsed 25: A=42, B=44, C=38 -> formula +17, observed 50 -> 68.
		assertEquals(68, Simulator.step(new MineState(24, 42, 44, 38, MineRules.CHAMBER_A, 50), false).stability());
	}

	@Test
	public void bSeesAsValueFromBeforeTheMove()
	{
		// Trace 1, elapsed 210: A=59 rising, B=44 falling. A leaves the band in this move, but B still
		// sees the old A and stays frozen; it starts moving on the next move.
		MineState s = new MineState(209, 59, 44, 0, MineRules.CHAMBER_A, 100);
		s = Simulator.step(s, false);
		assertEquals(60, s.ventA());
		assertEquals(44, s.ventB());
		s = run(s, 220);
		assertEquals(62, s.ventA());
		assertEquals(43, s.ventB());
	}

	@Test
	public void cIsFrozenWhileAAndBAreBothInTheBand()
	{
		MineState s = new MineState(9, 45, 44, 38, MineRules.CHAMBER_A, 50);
		s = Simulator.step(s, false);
		assertEquals(38, s.ventC());
	}

	@Test
	public void stabilityIsCappedAt100()
	{
		MineState s = new MineState(24, 50, 50, 50, 0, 90);
		assertEquals(100, Simulator.step(s, false).stability());
	}

	@Test
	public void theFiveMinuteUpdateUsesTheOldVentsAndNothingMoves()
	{
		// Trace 1, tick 742: A=66, B=34, C=0, stability 53 -> 50.
		MineState s = new MineState(499, 66, 34, 0, MineRules.CHAMBER_A, 53);
		MineState after = Simulator.step(s, false);
		assertEquals(66, after.ventA());
		assertEquals(34, after.ventB());
		assertEquals(50, after.stability());
	}

	@Test
	public void eruptionSetsStabilityToFive()
	{
		MineState s = new MineState(949, 50, 50, 50, 0, 80);
		MineState after = Simulator.step(s, false);
		assertEquals(5, after.stability());
		assertEquals(50, after.ventA());
	}

	@Test
	public void aSkippedMoveLeavesEveryVent()
	{
		MineState s = new MineState(129, 20, 30, 70, MineRules.CHAMBER_C, 60);
		MineState after = Simulator.step(s, true);
		assertEquals(20, after.ventA());
		assertEquals(30, after.ventB());
		assertEquals(70, after.ventC());
	}

	@Test
	public void anEventOnAnUpdateTickLeavesStability()
	{
		// Trace 2, elapsed 325 (tick 429): A=0, B=63, C=30 would give -3, but an earthquake fired
		// and stability stayed at 88.
		MineState s = new MineState(324, 0, 63, 30, 0, 88);
		assertEquals(88, Simulator.step(s, true).stability());
		assertEquals(85, Simulator.step(s, false).stability());
	}

	@Test(expected = IllegalArgumentException.class)
	public void onlyCycleTicksHaveEvents()
	{
		Simulator.step(new MineState(19, 20, 30, 70, 0, 60), true);
	}
}
