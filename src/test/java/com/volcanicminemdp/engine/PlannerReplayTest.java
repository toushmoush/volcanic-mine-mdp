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
	 * At the re-roll, with nothing checked and every chamber open, checking B and C lets the game
	 * run to the end: the best check plan leaves early in few runs (14%), since once seen they can
	 * be fixed again cheaply. Not checking and leaving when the updates say so (49%) is worth more
	 * here, by 12% counting the time an early exit saves for the next game, 3% without: the check
	 * trip costs mining in every run, leaving only in the bad ones. (8% early and 8% behind until
	 * mining was timed at the pace of play and time saved after 0:30 was counted.) (The first
	 * planner, which fixed leave times in advance, had to leave early in every run unless it
	 * checked first.)
	 */
	@Test
	public void checkingAfterTheRerollRarelyLeavesEarly() throws Exception
	{
		RecordedGame g = RecordedGame.load("/20261211T023317Z.tsv");
		Planner.Recommendation r = Planner.plan(at(g, 500), progress(g, 500), PlayerModel.TRACE_2, Planner.Settings.DEFAULT);
		Planner.Option best = r.best();
		Planner.Option check = r.ranked.stream().filter(o -> !o.branches.isEmpty()).findFirst().orElse(null);
		assertTrue("best " + best, best.safe);
		assertTrue("check " + check + " early " + check.early, check != null && check.safe && check.early < 0.2);
		assertTrue("check " + check.value + " against " + best.value, check.value > 0.85 * best.value);
		assertTrue("stay " + r.stay, r.stay.safe);
		// Leaving now is credited with the 450 ticks it saves for the next game, about 5,000 XP.
		assertTrue(best.value + " against leaving now " + r.leaveNow.value, best.value > 1.3 * r.leaveNow.value);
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
		Planner.Option o = Planner.checkThenDecide(Plan.stay(m.fastestExit()), trip, now + 1, exits,
			Planner.Ctx.of(f, s.checkRisk, p, m, s));
		double[] held = heldOut(o, f, p, m, now);
		System.out.printf("check B and C at 5:00: %.0f XP as planned, %.0f XP on fresh runs (risk %.4f), %.4f of runs unmatched%n",
			o.value, held[0], held[1], 1 - held[2]);
		assertTrue(held[2] > 0.999);
		assertEquals(o.value, held[0], 0.03 * o.value);
		assertEquals(2, new HashSet<>(Arrays.asList(o.observeWhat[0], o.observeWhat[1])).size());
	}

	/**
	 * A plan's leave rule is set on the runs that score it. On fresh runs the same rule should keep
	 * about the same value and stay near the risk limit: the best plan with no checks at the
	 * re-roll in games 2 and 4.
	 */
	@Test
	public void aLeaveRuleHoldsUpOnFreshRuns() throws Exception
	{
		for (String trace : new String[]{"/20261211T023317Z.tsv", "/20261211T054511Z.tsv"})
		{
			RecordedGame g = RecordedGame.load(trace);
			int now = 500;
			VentFilter f = at(g, now);
			Progress p = progress(g, now);
			PlayerModel m = PlayerModel.TRACE_2;
			Planner.Settings s = Planner.Settings.DEFAULT;
			Planner.Recommendation r = Planner.plan(f, p, m, s);
			Planner.Option open = null;
			for (Planner.Option o : r.ranked)
			{
				if (o.safe && o.branches.isEmpty() && o.forced && (open == null || o.value > open.value))
				{
					open = o;
				}
			}
			assertTrue("a safe plan that may leave early in " + trace, open != null);
			boolean[] checked = {f.checked(0), f.checked(1), f.checked(2)};
			Planner.Ctx fresh = Planner.Ctx.of(f, new Risk.Settings(s.risk.eventProbability, 20_000, 2), p, m, s);
			Timeline tl = Timeline.natural(p, m, open.plan, now, checked, Planner.Settings.DEFAULT.xpPerTickSaved);
			Planner.Option again = Planner.underRule(open.plan, tl, fresh.atUpdates(tl), null, fresh, now, open.rule);
			System.out.printf("%s: %s%n    on fresh runs %.0f XP, risk %.4f, leaves early in %.0f%%%n",
				trace, open, again.value, again.risk, 100 * again.early);
			assertEquals(open.value, again.value, 0.03 * open.value);
			assertTrue("fresh risk " + again.risk, again.risk < 3 * s.maxRisk);
		}
	}

	/**
	 * Scores a check plan's per-branch choices, each with its own leave rule, on 20,000 fresh runs:
	 * {value, risk, share of runs whose readings fall in a branch the plan has}.
	 */
	private static double[] heldOut(Planner.Option o, VentFilter f, Progress p, PlayerModel m, int now)
	{
		Planner.Settings s = Planner.Settings.DEFAULT;
		boolean[] checked = {f.checked(0), f.checked(1), f.checked(2)};
		Planner.Ctx fresh = Planner.Ctx.of(f, new Risk.Settings(s.checkRisk.eventProbability, 20_000, 2), p, m, s);
		Timeline tl0 = Timeline.natural(p, m, o.plan, now, checked, Planner.Settings.DEFAULT.xpPerTickSaved);
		Risk.Paths p0 = fresh.paths(tl0, o.observeTicks);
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
			int[] low = new int[o.observeTicks.length];
			for (int i = 0; i < low.length; i++)
			{
				low[i] = Planner.seenBy(p0, r, i, o.observeWhat[i]);
			}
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
			int[] members = e.getValue().stream().mapToInt(Integer::intValue).toArray();
			double mass = 0;
			for (int r : members)
			{
				mass += p0.weight(r);
			}
			Timeline tl = Timeline.natural(p, m, choice.plan, now, checked, Planner.Settings.DEFAULT.xpPerTickSaved);
			Planner.Option scored = Planner.underRule(choice.plan, tl, fresh.atUpdates(tl), members, fresh, o.decideAt, choice.rule);
			value += mass / matched * scored.value;
			risk += mass / matched * scored.risk;
		}
		return new double[]{value, risk, matched / total};
	}
}
