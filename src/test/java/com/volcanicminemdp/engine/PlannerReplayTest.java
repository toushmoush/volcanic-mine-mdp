package com.volcanicminemdp.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import org.junit.Test;

/**
 * Prints what the planner would have recommended after each stability update of game 2 (the only
 * trace with chat and boulder NPCs), next to what the user did. Trip times are masterByro's notes,
 * not the user's own, so this shows the planner's behaviour and speed, not advice to follow.
 */
public class PlannerReplayTest
{
	@Test
	public void secondGame() throws Exception
	{
		RecordedGame g = RecordedGame.load("/20261211T023317Z.tsv");
		VentFilter f = VentFilter.atGameStart(VentFilter.Settings.DEFAULT);
		StringBuilder out = new StringBuilder("Game 2: planner every 50 ticks (trip times from masterByro's notes)\n");
		long slowest = 0;
		for (int e = 1; e < Rewards.LAST_ACTION_TICK; e++)
		{
			f.advance(g.chambers[e], g.earthquake[e], g.ventA[e], g.ventB[e], g.ventC[e], g.stability[e]);
			// Every other update keeps the build quick: the early ones take a few seconds each.
			if (e % 50 != 0 || e == MineRules.LAST_UPDATE_TICK)
			{
				continue;
			}
			Progress p = new Progress(g.points[e], g.flips[e], g.chambers[e], g.stage[e], g.hitsLeft[e], 0);
			long t0 = System.nanoTime();
			Planner.Recommendation r = Planner.plan(f, p, PlayerModel.TRACE_2, Planner.Settings.DEFAULT);
			long ms = (System.nanoTime() - t0) / 1_000_000;
			slowest = Math.max(slowest, ms);
			out.append(String.format("t=%3d stab %3d ch %d pts %4d flips %d stage %d/%2d left [%d plans, %d ms]%n",
				e, g.stability[e], g.chambers[e], g.points[e], g.flips[e], g.stage[e], g.hitsLeft[e], r.ranked.size(), ms));
			out.append("    best: ").append(r.best()).append('\n');
			out.append("    stay: ").append(r.stay).append('\n');
		}
		System.out.print(out);
		assertTrue("slowest " + slowest + " ms", slowest < 10_000);
	}

	private static VentFilter at(RecordedGame g, int t)
	{
		VentFilter f = VentFilter.atGameStart(VentFilter.Settings.DEFAULT);
		for (int e = 1; e <= t; e++)
		{
			f.advance(g.chambers[e], g.earthquake[e], g.ventA[e], g.ventB[e], g.ventC[e], g.stability[e]);
		}
		return f;
	}

	private static Progress progress(RecordedGame g, int t)
	{
		return new Progress(g.points[t], g.flips[t], g.chambers[t], g.stage[t], g.hitsLeft[t], 0);
	}

	/**
	 * At the re-roll, with nothing checked and every chamber open, no plan that ignores what it will
	 * learn can stay long. Checking first, then choosing by what is seen, is worth far more.
	 */
	@Test
	public void checksAfterTheRerollInsteadOfLeavingEarly() throws Exception
	{
		RecordedGame g = RecordedGame.load("/20261211T023317Z.tsv");
		Planner.Recommendation r = Planner.plan(at(g, 500), progress(g, 500), PlayerModel.TRACE_2, Planner.Settings.DEFAULT);
		Planner.Option best = r.best();
		assertTrue("best " + best, best.safe && !best.branches.isEmpty());
		Planner.Option open = null;
		for (Planner.Option o : r.ranked)
		{
			if (o.safe && o.branches.isEmpty() && (open == null || o.value > open.value))
			{
				open = o;
			}
		}
		assertTrue(best.value > 1.5 * open.value);
		assertTrue("one way on for every reading " + best, best.decisions().size() > 1);
	}

	/**
	 * A check plan's value comes from choosing, per reading, on the same runs that score the
	 * choice. Scored on fresh runs the same choices should be worth about the same.
	 */
	@Test
	public void aCheckPlansValueHoldsUpOnFreshRuns() throws Exception
	{
		RecordedGame g = RecordedGame.load("/20261211T023317Z.tsv");
		int now = 500;
		VentFilter f = at(g, now);
		Progress p = progress(g, now);
		PlayerModel m = PlayerModel.TRACE_2;
		Planner.Settings s = Planner.Settings.DEFAULT;
		boolean[] checked = {f.checked(0), f.checked(1), f.checked(2)};
		int horizon = Risk.horizonFor(now);
		List<TripOption> exits = new ArrayList<>();
		TripOption trip = null;
		for (TripOption o : m.trips)
		{
			if (o.name.startsWith("from stage 3: check B, check C"))
			{
				trip = o;
			}
			if (o.anchor == TripOption.Anchor.EXIT && o != m.fastestExit())
			{
				exits.add(o);
			}
		}
		Plan base = Plan.stay(m.fastestExit());
		Planner.Option o = Planner.checkThenDecide(base, trip, now + 1, exits,
			new Planner.Ctx(Risk.draw(f, s.checkRisk), now, horizon, p, m, checked, s));

		Planner.Ctx fresh = new Planner.Ctx(Risk.draw(f, new Risk.Settings(s.checkRisk.eventProbability, 20_000, 2)),
			now, horizon, p, m, checked, s);
		Timeline tl0 = Timeline.natural(p, m, o.plan, now, checked);
		int[] ticks = {tl0.checks.get(0)[0], tl0.checks.get(1)[0]};
		Risk.Paths p0 = fresh.paths(tl0, ticks);
		Map<String, Planner.Branch> byReading = new HashMap<>();
		for (Planner.Branch b : o.branches)
		{
			byReading.put(Arrays.toString(b.low), b);
		}
		Map<Planner.Branch, List<Integer>> runs = new HashMap<>();
		double total = 0;
		double matched = 0;
		for (int r = 0; r < p0.size(); r++)
		{
			total += p0.weight(r);
			int[] low = {Simulator.ventB(p0.observed[0][r]) / Planner.CHECK_BIN * Planner.CHECK_BIN,
				Simulator.ventC(p0.observed[1][r]) / Planner.CHECK_BIN * Planner.CHECK_BIN};
			Planner.Branch b = byReading.get(Arrays.toString(low));
			if (b != null)
			{
				matched += p0.weight(r);
				runs.computeIfAbsent(b, k -> new ArrayList<>()).add(r);
			}
		}
		double value = 0;
		double risk = 0;
		for (Map.Entry<Planner.Branch, List<Integer>> e : runs.entrySet())
		{
			Planner.Option choice = e.getKey().choice;
			Timeline tl = new Timeline(p, m, choice.plan, now, choice.leave, checked);
			Planner.Dist d = Planner.Dist.of(fresh.paths(tl, new int[0]),
				e.getValue().stream().mapToInt(Integer::intValue).toArray(), fresh);
			Planner.Option scored = Planner.score(choice.plan, tl, d, fresh, true, now);
			value += d.mass / matched * scored.value;
			risk += d.mass / matched * scored.risk;
		}
		System.out.printf("check B and C at 5:00: %.0f XP as planned, %.0f XP on fresh runs (risk %.4f), %.4f of runs unmatched%n",
			o.value, value, risk, 1 - matched / total);
		assertTrue(matched / total > 0.999);
		assertEquals(o.value, value, 0.02 * o.value);
		assertEquals(2, new HashSet<>(Arrays.asList(tl0.checks.get(0)[1], tl0.checks.get(1)[1])).size());
	}
}
