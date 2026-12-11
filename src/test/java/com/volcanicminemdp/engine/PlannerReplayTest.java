package com.volcanicminemdp.engine;

import static org.junit.Assert.assertTrue;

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
}
