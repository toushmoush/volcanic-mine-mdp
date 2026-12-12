package com.volcanicminemdp.engine;

import static com.volcanicminemdp.engine.VentFilter.UNKNOWN;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class VentFilterTest
{
	private static final VentFilter.Settings NO_SILENT_EVENTS = new VentFilter.Settings(0, 100, 0, 100, 0);

	@Test
	public void startsUniformOverTheStartRange()
	{
		VentFilter f = VentFilter.atGameStart(new VentFilter.Settings(30, 70, 0, 100, 0));
		assertEquals(41 * 41 * 41, f.candidates());
		assertEquals(1.0 / 41, f.marginal(0)[50], 1e-12);
		assertEquals(0, f.marginal(0)[29], 0);
	}

	@Test
	public void checkingAllThreeLeavesOneCandidateThatFollowsTheSimulator()
	{
		VentFilter f = VentFilter.atGameStart(NO_SILENT_EVENTS);
		f.advance(0, false, 40, 60, 20, 50);
		assertEquals(1, f.candidates());

		MineState s = new MineState(1, 40, 60, 20, 0, 50);
		for (int t = 2; t <= 60; t++)
		{
			s = Simulator.step(s, false);
			f.advance(0, false, s.ventA(), s.ventB(), s.ventC(), s.stability());
		}
		assertEquals(1, f.candidates());
		assertEquals(0, f.resets());
		assertEquals(s.stability(), f.stability());
	}

	@Test
	public void aStabilityUpdatePinsTheUncheckedVentToValuesWithTheRightScore()
	{
		VentFilter f = VentFilter.atGameStart(NO_SILENT_EVENTS);
		// A=50 and B=50 checked at tick 1, C unknown; all chambers unblocked, so everything falls.
		MineState truth = new MineState(1, 50, 50, 30, 0, 50);
		f.advance(0, false, 50, 50, UNKNOWN, 50);
		while (truth.elapsed() < 25)
		{
			truth = Simulator.step(truth, false, true);
			f.advance(0, false, truth.ventA(), truth.ventB(), UNKNOWN, truth.stability(), VentFilter.NO_BEAST);
		}
		// No lava beast yet, so the update had its +1. Every surviving C must reproduce the observed
		// change with it, or be 1 off (the filter's small allowance either way).
		int observedChange = truth.stability() - 50;
		f.forEach((a, b, c, p) -> assertTrue(Math.abs(MineRules.stabilityChange(a, b, c) + MineRules.NO_BEAST_BONUS - observedChange) <= 1));
		assertTrue(f.marginal(2)[truth.ventC()] > 0);
		assertTrue("C narrowed to " + f.candidates(), f.candidates() < 22); // about three times what one formula allows
	}

	@Test
	public void anEarthquakeOnAMoveTickMeansNothingMoved()
	{
		VentFilter f = VentFilter.atGameStart(new VentFilter.Settings(0, 100, 0, 100, 0.1));
		for (int t = 1; t <= 9; t++)
		{
			f.advance(0, false, 30, 30, 30, 50);
		}
		// Elapsed 10 is an event tick and a move tick; the earthquake cancels the move.
		f.advance(0, true, 30, 30, 30, 50);
		assertEquals(1, f.candidates());
		assertEquals(0, f.resets());
	}

	@Test
	public void aSilentEventExplainsAMissingMove()
	{
		VentFilter f = VentFilter.atGameStart(new VentFilter.Settings(0, 100, 0, 100, 0.1));
		for (int t = 1; t <= 9; t++)
		{
			f.advance(0, false, 30, 30, 30, 50);
		}
		f.advance(0, false, 30, 30, 30, 50);
		assertEquals(0, f.resets());
	}

	@Test
	public void theRerollForgetsTheOldVents()
	{
		VentFilter f = VentFilter.atGameStart(new VentFilter.Settings(0, 100, 25, 75, 0));
		MineState s = new MineState(1, 60, 60, 60, 0, 50);
		f.advance(0, false, 60, 60, 60, 50);
		while (s.elapsed() < MineRules.REROLL_TICK - 1)
		{
			s = Simulator.step(s, false);
			f.advance(0, false, s.ventA(), s.ventB(), s.ventC(), s.stability());
		}
		s = Simulator.step(s, false);
		f.advance(0, false, UNKNOWN, UNKNOWN, UNKNOWN, s.stability());
		assertEquals(51 * 51 * 51, f.candidates());
	}

	@Test
	public void credibleIntervalTrimsTheTails()
	{
		VentFilter f = VentFilter.atGameStart(new VentFilter.Settings(40, 59, 0, 100, 0));
		assertArrayEquals(new int[]{40, 59}, f.credibleInterval(0, 1.0));
		int[] ninety = f.credibleInterval(0, 0.9);
		assertEquals(18, ninety[1] - ninety[0] + 1);
	}
}
