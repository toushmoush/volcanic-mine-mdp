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
			f.advance(g.chambers[e], g.earthquake[e], g.ventA[e], g.ventB[e], g.ventC[e], g.stability[e], g.beast[e]);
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
			f.advance(g.chambers[e], g.earthquake[e], g.ventA[e], g.ventB[e], g.ventC[e], g.stability[e], g.beast[e]);
		}
		return f;
	}

	private static Progress progress(RecordedGame g, int t)
	{
		return new Progress(g.points[t], g.flips[t], g.chambers[t], g.stage[t], g.hitsLeft[t], 0);
	}

	/**
	 * The user's first death (2026-12-12T00:08Z): at 0:45 left, 8 hits of stage 5 to go, which at
	 * the pace of play end after the last tick to leave stage 5 safely (53 ticks out, and the
	 * 10-tick margin). The advice must say when that is, since nothing is re-planned after 0:45.
	 * The user finished the boulder at e=947 and reached the rope at e=1001, a tick late.
	 */
	@Test
	public void theLastTickToLeaveIsKnownAtTheLastUpdate() throws Exception
	{
		RecordedGame g = RecordedGame.load("/20261212T000819Z.tsv");
		Progress p = progress(g, 925);
		assertEquals(5, p.stage);
		PlayerModel m = PlayerModel.TRACE_2;
		int deadline = Planner.deadline(p, m, Plan.stay(m.fastestExit()), 925, new boolean[]{true, true, true});
		assertEquals(MineRules.GAME_TICKS - 1 - (int) Math.ceil(m.exitTicks(m.fastestExit(), 5)), deadline);
		assertTrue("deadline " + deadline, deadline < 947);
	}

	/**
	 * Before the first chip the player is on the opening walk, but a fix from stage 1 can still be
	 * planned for once they are there: in the user's game of 2026-12-11T23:32Z, with A rising at 74
	 * and B falling at 41 after the start trip, the advice at 9:23 left was LEAVE NOW, though a
	 * safe fix from stage 1 was on offer twenty ticks later.
	 */
	@Test
	public void aGameThatTurnsBadOnTheOpeningWalkCanStillBeFixed() throws Exception
	{
		RecordedGame g = RecordedGame.load("/20261211T233215Z.tsv");
		Planner.Recommendation r = Planner.plan(at(g, 62), progress(g, 62), PlayerModel.TRACE_2, Planner.Settings.DEFAULT);
		assertTrue("best " + r.best(), r.best().safe && r.best() != r.leaveNow);
	}

	/**
	 * Advice keeps to the plan shown while it is within the margin of the best, and otherwise
	 * prefers mining on to a trip worth no more than the margin: at 9:45 left in the user's game of
	 * 2026-12-11T23:34Z, "check A, block A if under 40, check B" and "check A and B, then decide"
	 * were 145 XP apart, and the advice switched between them before A could be reached.
	 */
	@Test
	public void adviceKeepsToAPlanWithinTheMargin() throws Exception
	{
		RecordedGame g = RecordedGame.load("/20261211T233412Z.tsv");
		Planner.Recommendation r = Planner.plan(at(g, 25), progress(g, 25), PlayerModel.TRACE_2, Planner.Settings.DEFAULT);
		Planner.Option best = r.best();
		for (Planner.Option o : r.ranked)
		{
			if (o.safe && o.value >= best.value - Planner.Recommendation.MARGIN)
			{
				Planner.Option kept = r.choose(o.shape());
				assertEquals(o.shape(), kept.shape());
				assertTrue(kept.value >= best.value - Planner.Recommendation.MARGIN);
			}
		}
		Planner.Option fresh = r.choose(null);
		assertTrue(fresh == best || fresh == r.stay && r.stay.value >= best.value - Planner.Recommendation.MARGIN);
		assertTrue("an unknown plan is not kept", r.choose("no such plan") == fresh);
	}

	/**
	 * At the re-roll in game 2 (nothing checked, every chamber open) every plan the planner offers
	 * keeps within the death limit: the best, the best check plan and staying. How they compare
	 * (values, how often they leave early) is tracked in {@code snapshots/planner.tsv}, not held
	 * to thresholds here: those numbers move whenever the model improves.
	 */
	@Test
	public void everyPlanAtTheRerollIsSafe() throws Exception
	{
		RecordedGame g = RecordedGame.load("/20261211T023317Z.tsv");
		Planner.Recommendation r = Planner.plan(at(g, 500), progress(g, 500), PlayerModel.TRACE_2, Planner.Settings.DEFAULT);
		Planner.Option check = r.ranked.stream().filter(o -> !o.branches.isEmpty()).findFirst().orElse(null);
		assertTrue("best " + r.best(), r.best().safe);
		assertTrue("check " + check, check != null && check.safe);
		assertTrue("stay " + r.stay, r.stay.safe);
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
		Planner.Option o = CheckPlans.checkThenDecide(Plan.stay(m.fastestExit()), trip, now + 1, exits,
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
			Planner.Option again = Scoring.underRule(open.plan, tl, fresh.atUpdates(tl), null, fresh, now, open.rule);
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
				low[i] = CheckPlans.seenBy(p0, r, i, o.observeWhat[i]);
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
			Planner.Option scored = Scoring.underRule(choice.plan, tl, fresh.atUpdates(tl), members, fresh, o.decideAt, choice.rule);
			value += mass / matched * scored.value;
			risk += mass / matched * scored.risk;
		}
		return new double[]{value, risk, matched / total};
	}
}
