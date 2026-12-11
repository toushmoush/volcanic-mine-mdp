package com.volcanicminemdp.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Runs the filter through recorded games from the start, with every vent unknown until the player
 * checked it. The filter must never be contradicted (no resets), which means every value later
 * revealed by a check was still considered possible. Also prints how sharp it was just before each
 * check, as a progress measure.
 */
public class FilterReplayTest
{
	private static final String[] NAMES = {"A", "B", "C"};

	static VentFilter replay(RecordedGame g, VentFilter.Settings settings, StringBuilder report)
	{
		VentFilter f = VentFilter.atGameStart(settings);
		for (int e = 1; e <= MineRules.ERUPTION_TICK; e++)
		{
			for (int v = 0; v < 3; v++)
			{
				boolean revealed = g.vent(v, e - 1) == VentFilter.UNKNOWN && g.vent(v, e) != VentFilter.UNKNOWN;
				// Checks on move ticks are skipped here: the belief one tick earlier is before the move.
				if (revealed && !MineRules.isMoveTick(e))
				{
					double[] m = f.marginal(v);
					int truth = g.vent(v, e);
					double near = 0;
					for (int x = Math.max(0, truth - 2); x <= Math.min(100, truth + 2); x++)
					{
						near += m[x];
					}
					int[] ci = f.credibleInterval(v, 0.9);
					report.append(String.format("  t=%d check %s=%d: P(true value)=%.3f, P(within 2)=%.3f, 90%% interval %d-%d%n",
						e, NAMES[v], truth, m[truth], near, ci[0], ci[1]));
				}
			}
			int before = f.resets();
			f.advance(g.chambers[e], g.earthquake[e], g.ventA[e], g.ventB[e], g.ventC[e], g.stability[e]);
			if (f.resets() > before)
			{
				report.append(String.format("  RESET at t=%d: shown A=%d B=%d C=%d stability %d (was %d) chambers %d quake %b%n",
					e, g.ventA[e], g.ventB[e], g.ventC[e], g.stability[e], g.stability[e - 1], g.chambers[e], g.earthquake[e]));
			}
		}
		return f;
	}

	@Test
	public void secondGameIsNeverContradicted() throws Exception
	{
		RecordedGame g = RecordedGame.load("/20261211T023317Z.tsv");
		StringBuilder report = new StringBuilder("Game 2, default settings:\n");
		VentFilter f = replay(g, VentFilter.Settings.DEFAULT, report);
		System.out.print(report);
		assertEquals(0, f.resets());
		assertTrue(g.hasChat);
	}

	@Test
	public void firstGameIsNeverContradicted() throws Exception
	{
		// No chat in this trace, so every event is "silent" to the filter.
		RecordedGame g = RecordedGame.load("/2026-12-10-solo-1.txt");
		StringBuilder report = new StringBuilder("Game 1, default settings:\n");
		VentFilter f = replay(g, VentFilter.Settings.DEFAULT, report);
		System.out.print(report);
		assertEquals(0, f.resets());
	}
}
