package com.volcanicminemdp.engine;

import static com.volcanicminemdp.engine.VentFilter.UNKNOWN;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import org.junit.Test;

public class RiskTest
{
	// Beasts as plain stepping has them, so the runs can be compared with it exactly.
	private static final Risk.Settings NO_EVENTS = new Risk.Settings(0, 20_000, 1, true);
	private static final Risk.Settings ALL_EVENTS = new Risk.Settings(1, 20_000, 1, true);
	private static final VentFilter.Settings ANY_VENTS = new VentFilter.Settings(0, 100, 0, 100, 0);

	/** Lowest stability reached (0 = collapse) and the collapse tick (-1 if none), by plain stepping. */
	static int[] reference(MineState s, ChamberPlan plan, int horizon, boolean allEvents)
	{
		int min = Math.min(s.stability(), MineRules.MAX_STABILITY);
		while (s.elapsed() < horizon)
		{
			int t = s.elapsed() + 1;
			boolean event = allEvents && MineRules.isEventTick(t) && (MineRules.isMoveTick(t) || MineRules.isUpdateTick(t));
			s = Simulator.step(s.withChambers(plan.at(t)), event);
			if (s.stability() <= 0)
			{
				return new int[]{0, t};
			}
			min = Math.min(min, s.stability());
		}
		return new int[]{min, -1};
	}

	private static VentFilter known(int chambers, int a, int b, int c)
	{
		VentFilter f = VentFilter.atGameStart(ANY_VENTS);
		f.advance(chambers, false, a, b, c, MineRules.START_STABILITY);
		return f;
	}

	@Test
	public void pathsShowWhatTheSimulatorWouldAtEachObservedTick()
	{
		MineState s = new MineState(100, 40, 60, 55, MineRules.CHAMBER_B, 80);
		VentFilter f = VentFilter.known(s, VentFilter.Settings.DEFAULT);
		ChamberPlan plan = ChamberPlan.constant(MineRules.CHAMBER_B).then(150, 0);
		int[] observe = {100, 120, 150, 300, 500};
		Risk.Paths p = Risk.paths(Risk.draw(f, new Risk.Settings(0, 10, 1, true)), plan, 500, 60, observe);
		int below = Risk.Paths.NEVER;
		for (int t = 101, i = 1; t <= 500; t++)
		{
			s = Simulator.step(s.withChambers(plan.at(t)), false);
			if (below == Risk.Paths.NEVER && s.stability() < 60)
			{
				below = t;
			}
			if (i < observe.length && t == observe[i])
			{
				assertEquals("tick " + t, s.ventA() << 16 | s.ventB() << 8 | s.ventC(), p.observed[i][0]);
				i++;
			}
		}
		assertEquals(40 << 16 | 60 << 8 | 55, p.observed[0][0]);
		assertEquals(below, p.below[0]);
	}

	@Test
	public void ventsFallingToZeroCollapseOnTheThirdUpdate()
	{
		// All unblocked, vents 5 -> 1 by the first update: 50 - 22 + 1 = 29, then 4, then -21.
		VentFilter f = known(0, 5, 5, 5);
		Risk.Result r = Risk.evaluate(f, ChamberPlan.constant(0), 500, NO_EVENTS);
		assertEquals(1, r.collapse(), 0);
		assertEquals(0, r.collapseBy(74), 0);
		assertEquals(1, r.collapseBy(75), 0);
		assertEquals(1, r.runs());
	}

	@Test
	public void oneKnownStateMatchesTheSimulator()
	{
		int chambers = MineRules.CHAMBER_B;
		VentFilter f = known(chambers, 30, 60, 80);
		int[] expected = reference(new MineState(1, 30, 60, 80, chambers, 50), ChamberPlan.constant(chambers), 500, false);
		Risk.Result r = Risk.evaluate(f, ChamberPlan.constant(chambers), 500, NO_EVENTS);
		assertEquals(1, r.below(expected[0] + 1) - r.below(expected[0]), 0);
	}

	@Test
	public void eventsOnEveryCycleTickMatchTheSimulatorWithEvents()
	{
		// Falling vents: the event at 25 cancels the first update, which delays the collapse.
		VentFilter f = known(0, 12, 12, 12);
		int[] expected = reference(new MineState(1, 12, 12, 12, 0, 50), ChamberPlan.constant(0), 500, true);
		int[] without = reference(new MineState(1, 12, 12, 12, 0, 50), ChamberPlan.constant(0), 500, false);
		// The scenario must be one where events change the outcome, or this test proves nothing.
		assertNotEquals(expected[1], without[1]);
		Risk.Result r = Risk.evaluate(f, ChamberPlan.constant(0), 500, ALL_EVENTS);
		assertEquals(1, r.collapse(), 0);
		assertEquals(0, r.collapseBy(expected[1] - 1), 0);
		assertEquals(1, r.collapseBy(expected[1]), 0);
	}

	@Test
	public void plannedFixesFollowTheSimulator()
	{
		// Block all three at tick 30: the vents turn around and climb back.
		ChamberPlan plan = ChamberPlan.constant(0).then(30, 7);
		VentFilter f = known(0, 5, 5, 5);
		int[] expected = reference(new MineState(1, 5, 5, 5, 0, 50), plan, 500, false);
		Risk.Result r = Risk.evaluate(f, plan, 500, NO_EVENTS);
		assertEquals(expected[1] < 0 ? 0 : 1, r.collapse(), 0);
		assertEquals(1, r.below(expected[0] + 1) - r.below(expected[0]), 0);
	}

	private static double[] bruteForce(VentFilter f, int chambers, int horizon, int threshold)
	{
		double[] p = new double[2];
		f.forEach((a, b, c, w) ->
		{
			int[] out = reference(new MineState(f.elapsed(), a, b, c, chambers, f.stability()),
				ChamberPlan.constant(chambers), horizon, false);
			p[0] += out[0] == 0 ? w : 0;
			p[1] += out[0] < threshold ? w : 0;
		});
		return p;
	}

	@Test
	public void everyCombinationIsRunWhenTheyFitTheBudget()
	{
		VentFilter f = VentFilter.atGameStart(new VentFilter.Settings(40, 59, 0, 100, 0));
		f.advance(MineRules.CHAMBER_A, false, UNKNOWN, UNKNOWN, UNKNOWN, 50);
		double[] expected = bruteForce(f, MineRules.CHAMBER_A, 300, 30);
		Risk.Result r = Risk.evaluate(f, ChamberPlan.constant(MineRules.CHAMBER_A), 300, NO_EVENTS);
		assertEquals(8000, r.runs());
		assertEquals(expected[0], r.collapse(), 1e-9);
		assertEquals(expected[1], r.below(30), 1e-9);
	}

	@Test
	public void samplingAgreesWithBruteForceWhenTheyDoNot()
	{
		VentFilter f = VentFilter.atGameStart(new VentFilter.Settings(20, 80, 0, 100, 0));
		f.advance(MineRules.CHAMBER_A, false, UNKNOWN, UNKNOWN, UNKNOWN, 50);
		double[] expected = bruteForce(f, MineRules.CHAMBER_A, 300, 30);
		Risk.Result r = Risk.evaluate(f, ChamberPlan.constant(MineRules.CHAMBER_A), 300, NO_EVENTS);
		System.out.printf("brute force P(collapse)=%.4f P(<30)=%.4f; sampled %.4f %.4f%n",
			expected[0], expected[1], r.collapse(), r.below(30));
		assertEquals(20_000, r.runs());
		// Standard error is at most 0.0035 at 20,000 draws.
		assertEquals(expected[0], r.collapse(), 0.015);
		assertEquals(expected[1], r.below(30), 0.015);
	}

	@Test(expected = IllegalArgumentException.class)
	public void theHorizonCannotCrossTheReroll()
	{
		Risk.evaluate(known(0, 50, 50, 50), ChamberPlan.constant(0), 501, NO_EVENTS);
	}

	@Test
	public void planChangesApplyFromTheirTick()
	{
		ChamberPlan p = ChamberPlan.constant(1).then(30, 3).then(60, 0);
		assertEquals(1, p.at(29));
		assertEquals(3, p.at(30));
		assertEquals(3, p.at(59));
		assertEquals(0, p.at(400));
	}
}
