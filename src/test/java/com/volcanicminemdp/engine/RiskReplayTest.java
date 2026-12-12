package com.volcanicminemdp.engine;

import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Prints the risk the plugin would have shown after each stability update of the recorded games,
 * to the end of that half with the chambers left as they were. Neither game collapsed. Not a
 * calibration test (two games cannot be), but a check on speed and on the numbers looking sane.
 */
public class RiskReplayTest
{
	private static long replay(String resource, String name) throws Exception
	{
		RecordedGame g = RecordedGame.load(resource);
		VentFilter f = VentFilter.atGameStart(VentFilter.Settings.DEFAULT);
		StringBuilder out = new StringBuilder(name + ": after each update, risk to the end of the half if nothing changes\n");
		long slowest = 0;
		for (int e = 1; e <= MineRules.LAST_UPDATE_TICK; e++)
		{
			f.advance(g.chambers[e], g.earthquake[e], g.ventA[e], g.ventB[e], g.ventC[e], g.stability[e], g.beast[e]);
			if (!MineRules.isUpdateTick(e) || e == MineRules.LAST_UPDATE_TICK)
			{
				continue;
			}
			long t0 = System.nanoTime();
			Risk.Result r = Risk.evaluate(f, g.chambers[e]);
			long micros = (System.nanoTime() - t0) / 1000;
			slowest = Math.max(slowest, micros);
			out.append(String.format("  t=%3d stab %3d chambers %d candidates %7d: P(collapse by %d)=%.3f P(<20)=%.3f [%d runs, %d ms]%n",
				e, f.stability(), g.chambers[e], f.candidates(), r.horizon(), r.collapse(), r.below(20), r.runs(), micros / 1000));
		}
		System.out.print(out);
		return slowest;
	}

	@Test
	public void secondGame() throws Exception
	{
		long slowest = replay("/20261211T023317Z.tsv", "Game 2");
		assertTrue("slowest evaluation " + slowest / 1000 + " ms", slowest < 2_000_000);
	}

	@Test
	public void firstGame() throws Exception
	{
		long slowest = replay("/2026-12-10-solo-1.txt", "Game 1");
		assertTrue("slowest evaluation " + slowest / 1000 + " ms", slowest < 2_000_000);
	}
}
