package com.volcanicminemdp.engine;

import static com.volcanicminemdp.engine.TripOption.Anchor.AFTER;
import static com.volcanicminemdp.engine.TripOption.Anchor.AT;
import static com.volcanicminemdp.engine.TripOption.Anchor.EXIT;
import static com.volcanicminemdp.engine.TripOption.Kind.CHECK;
import static com.volcanicminemdp.engine.TripOption.Kind.TOGGLE;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import org.junit.Test;

public class PlannerTest
{
	private static final TripOption EXIT_49 = new TripOption("leave", EXIT, 0, 49, 0,
		new TripOption.Kind[0], new int[0], new double[0]);
	private static final TripOption FIX_B_AT_1 = new TripOption("fix B from 1", AT, 1, 40, 0,
		new TripOption.Kind[]{TOGGLE}, new int[]{1}, new double[]{20});
	private static final TripOption FIX_B_AT_2 = new TripOption("fix B from 2", AT, 2, 40, 0,
		new TripOption.Kind[]{TOGGLE}, new int[]{1}, new double[]{20});
	private static final TripOption FIX_A_AFTER_1 = new TripOption("fix A after 1", AFTER, 1, 45, 15,
		new TripOption.Kind[]{TOGGLE}, new int[]{0}, new double[]{30});
	private static final TripOption CHECK_C_AT_1 = new TripOption("check C from 1", AT, 1, 20, 0,
		new TripOption.Kind[]{CHECK}, new int[]{2}, new double[]{10});

	/** Slow enough (5 ticks a hit) that the boulder cannot be finished: every lost tick costs. */
	private static final PlayerModel SLOW = new PlayerModel(5, 10, 50, 88, 1,
		Arrays.asList(EXIT_49, FIX_B_AT_1, FIX_B_AT_2, FIX_A_AFTER_1, CHECK_C_AT_1));
	/** Fast enough (2 ticks a hit) to finish the boulder with time to spare. */
	private static final PlayerModel FAST = new PlayerModel(2, 10, 50, 88, 1, SLOW.trips);
	private static final VentFilter.Settings ANY_VENTS = new VentFilter.Settings(0, 100, 0, 100, 0);
	private static final boolean[] NONE_CHECKED = {false, false, false};

	private static double sum(double[] v, int from, int to)
	{
		double s = 0;
		for (int t = from; t <= to; t++)
		{
			s += v[t];
		}
		return s;
	}

	private static Timeline timeline(PlayerModel m, Plan p)
	{
		return Timeline.natural(Progress.start(0), m, p, 0, NONE_CHECKED, Planner.Settings.DEFAULT.xpPerTickSaved);
	}

	@Test
	public void miningTakesEachStageInTurnWithATransitionBetween()
	{
		Timeline t = timeline(FAST, Plan.stay(EXIT_49));
		assertTrue(t.valid);
		// Stage 1: 41 hits at 2 ticks each, ticks 1-82; then 10 ticks of transition.
		assertEquals(41 * FAST.pointsPerHit(1), sum(t.points, 1, 82), 1e-9);
		assertEquals(0, sum(t.points, 83, 92), 0);
		assertEquals(FAST.pointsPerHit(2) / 2, t.points[93], 1e-9);
	}

	@Test
	public void aMidStageTripCostsTheSameWhicheverStageItIsMadeFrom()
	{
		double none = sum(timeline(SLOW, Plan.stay(EXIT_49)).points, 0, 1000);
		Timeline fromOne = timeline(SLOW, Plan.stay(EXIT_49).with(FIX_B_AT_1, 50));
		Timeline fromTwo = timeline(SLOW, Plan.stay(EXIT_49).with(FIX_B_AT_2, 300));
		assertTrue(fromOne.valid && fromTwo.valid);
		double one = sum(fromOne.points, 0, 1000);
		double two = sum(fromTwo.points, 0, 1000);
		// Both push the rest of the game back 40 ticks: what is lost is the last 40 ticks of mining.
		assertEquals(one, two, 1e-6);
		assertTrue(none - one > 0);
	}

	@Test
	public void tripsCostNothingWhenTheBoulderWouldBeFinishedAnyway()
	{
		double none = sum(timeline(FAST, Plan.stay(EXIT_49)).points, 0, 1000);
		double with = sum(timeline(FAST, Plan.stay(EXIT_49).with(FIX_B_AT_1, 50)).points, 0, 1000);
		assertEquals(none, with, 1e-6);
	}

	@Test
	public void aTripAtAStageChangeCostsOnlyItsExtraWalk()
	{
		Timeline plain = timeline(SLOW, Plan.stay(EXIT_49));
		Timeline after = timeline(SLOW, Plan.stay(EXIT_49).with(FIX_A_AFTER_1, -1));
		Timeline mid = timeline(SLOW, Plan.stay(EXIT_49).with(FIX_B_AT_1, 50));
		double lostAfter = sum(plain.points, 0, 1000) - sum(after.points, 0, 1000);
		double lostMid = sum(plain.points, 0, 1000) - sum(mid.points, 0, 1000);
		// 30 extra ticks (45 - 15) against a 40-tick return trip, both lost at the end of the game.
		assertEquals(30.0 / 40, lostAfter / lostMid, 1e-6);
		// Stage 1 ends at tick 205 (41 hits at 5); the toggle comes 30 ticks after leaving it.
		assertEquals(205 + 30, after.toggles.get(0)[0]);
	}

	@Test
	public void togglesFlipTheChamberAtTheirTick()
	{
		Timeline t = new Timeline(Progress.start(MineRules.CHAMBER_B), SLOW,
			Plan.stay(EXIT_49).with(FIX_B_AT_1, 50), 0, 950, NONE_CHECKED);
		assertEquals(70, t.toggles.get(0)[0]);
		ChamberPlan c = t.chamberPlan(MineRules.CHAMBER_B);
		assertEquals(MineRules.CHAMBER_B, c.at(69));
		assertEquals(0, c.at(70));
		assertEquals(Rewards.FLIP_POINTS, t.bonusPoints);
	}

	@Test
	public void checksPayOnlyForUncheckedVents()
	{
		Plan check = Plan.stay(EXIT_49).with(CHECK_C_AT_1, 50);
		assertEquals(Rewards.CHECK_POINTS, timeline(SLOW, check).bonusPoints);
		Timeline already = new Timeline(Progress.start(0), SLOW, check, 0, 950, new boolean[]{false, false, true});
		assertEquals(0, already.bonusPoints);
	}

	@Test
	public void leavingIsTimedFromTheStageThePlayerIsOn()
	{
		PlayerModel m = PlayerModel.TRACE_2;
		TripOption plain = m.fastestExit();
		TripOption viaBC = UvmTimes.OPTIONS.get(UvmTimes.OPTIONS.size() - 1);
		// Measured or noted times, plus the 10-tick margin for misclicks.
		assertEquals(31 + 10, m.exitTicks(plain, 4), 0);
		assertEquals(53 + 10, m.exitTicks(plain, 5), 0);
		assertEquals(53 + 10, m.exitTicks(plain, 6), 0); // boulder finished: at stage 5's spot
		// Exits that check vents start at stage 5's boulder: from stage 3, walk there first.
		assertEquals(26 + 26 + viaBC.total + 10, m.exitTicks(viaBC, 3), 1e-9);

		// Deep in stage 3 at the end, the plain exit leaves at the last tick of play; via B and C
		// it has to start out early enough to make the walk.
		Progress late = new Progress(0, 0, 0, 3, 41, 0);
		assertEquals(Rewards.LAST_ACTION_TICK, Timeline.natural(late, m, Plan.stay(plain), 900, NONE_CHECKED, Planner.Settings.DEFAULT.xpPerTickSaved).leave);
		Timeline via = Timeline.natural(late, m, Plan.stay(viaBC), 800, NONE_CHECKED, Planner.Settings.DEFAULT.xpPerTickSaved);
		assertEquals(MineRules.GAME_TICKS - 1 - (int) Math.ceil(m.exitTicks(viaBC, 3)), via.leave);
		assertTrue(via.valid);
	}

	@Test
	public void aTripAtTheWrongStageIsNotAPlan()
	{
		assertFalse(timeline(SLOW, Plan.stay(EXIT_49).with(FIX_B_AT_2, 50)).valid);
	}

	private static VentFilter known(int chambers, int a, int b, int c, int until)
	{
		VentFilter f = VentFilter.atGameStart(ANY_VENTS);
		MineState s = new MineState(1, a, b, c, chambers, MineRules.START_STABILITY);
		f.advance(chambers, false, a, b, c, s.stability());
		while (s.elapsed() < until)
		{
			s = Simulator.step(s, false);
			f.advance(chambers, false, s.ventA(), s.ventB(), s.ventC(), s.stability());
		}
		return f;
	}

	@Test
	public void fixesRatherThanRiskingACertainCollapse()
	{
		// Game 2's opening: B blocked and rising, A and C falling; left alone it collapses.
		VentFilter f = known(MineRules.CHAMBER_B, 45, 70, 60, 50);
		Progress p = new Progress(150, 0, MineRules.CHAMBER_B, 1, 30, 0);
		Planner.Recommendation r = Planner.plan(f, p, PlayerModel.TRACE_2, Planner.Settings.DEFAULT);
		assertTrue("stay " + r.stay, r.stay.forced);
		Planner.Option best = r.best();
		assertTrue("best " + best, best.safe && !best.forced && !best.plan.choices().isEmpty());
		assertTrue(best.value > r.stay.value);
	}

	@Test
	public void leavesInTimeWhenNothingCanSaveTheMine()
	{
		// Second half, every vent at 0: -25 an update. 60 -> 35 (625) -> 10 (650) -> -15 (675).
		VentFilter f = VentFilter.known(new MineState(600, 0, 0, 0, 0, 60), ANY_VENTS);
		Progress p = new Progress(900, 6, 0, 3, 20, 0);
		Planner.Option best = Planner.plan(f, p, PlayerModel.TRACE_2, Planner.Settings.DEFAULT).best();
		assertTrue("best " + best, best.safe);
		// Out (from stage 3) before stability goes below 10 at 675.
		int walk = (int) Math.ceil(PlayerModel.TRACE_2.exitTicks(best.plan.exit(), 3));
		assertTrue("best " + best, best.leave + walk < 675);
		assertTrue("best " + best, best.forced || best.leave == 600);
	}

	@Test
	public void staysPutWhenSafeWithNothingToGain()
	{
		// Late, full stability, vents in band and all checked, flips spent.
		VentFilter late = VentFilter.known(new MineState(899, 50, 50, 50, 0, 100), ANY_VENTS);
		Progress p = new Progress(1500, 6, 0, 5, 30, 0);
		Planner.Recommendation r = Planner.plan(late, p, PlayerModel.TRACE_2, Planner.Settings.DEFAULT);
		Planner.Option best = r.best();
		assertTrue("best " + best, best.safe && !best.forced && best.plan.choices().isEmpty());
		assertEquals(PlayerModel.TRACE_2.fastestExit(), best.plan.exit());
		for (Planner.Option o : r.ranked)
		{
			assertTrue("nothing left to check: " + o, o.branches.isEmpty());
		}
	}
}
