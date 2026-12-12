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
		return replay(g, settings, report, MineRules.ERUPTION_TICK);
	}

	/** Replays up to tick {@code end}: a game the player left early has nothing to show after it. */
	static VentFilter replay(RecordedGame g, VentFilter.Settings settings, StringBuilder report, int end)
	{
		VentFilter f = VentFilter.atGameStart(settings);
		for (int e = 1; e <= end; e++)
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
			f.advance(g.chambers[e], g.earthquake[e], g.ventA[e], g.ventB[e], g.ventC[e], g.stability[e], g.beast[e]);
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
	public void fourthGameIsNeverContradicted() throws Exception
	{
		// A full game: chamber A blocked at the start and unblocked at e=53, B and C checked
		// north at 515 and 529, four flips of B in the stage 3 to 4 change, B blocked at 754.
		RecordedGame g = RecordedGame.load("/20261211T054511Z.tsv");
		StringBuilder report = new StringBuilder("Game 4, default settings:\n");
		VentFilter f = replay(g, VentFilter.Settings.DEFAULT, report);
		System.out.print(report);
		assertEquals(0, f.resets());
	}

	@Test
	public void sixthGameIsNeverContradicted() throws Exception
	{
		// A full game timing rescue-like trips: B unblocked from stage 1, then from stage 3 and
		// stage 4 out to north B and C and back past chambers B and C.
		RecordedGame g = RecordedGame.load("/20261211T170011Z.tsv");
		StringBuilder report = new StringBuilder("Game 6, default settings:\n");
		VentFilter f = replay(g, VentFilter.Settings.DEFAULT, report);
		System.out.print(report);
		assertEquals(0, f.resets());
	}

	@Test
	public void noRecordedGameIsEverContradicted() throws Exception
	{
		java.util.List<String> all = RecordedGame.allTraces();
		assertTrue(all.size() >= 11);
		for (String name : all)
		{
			// Up to the tick before the player left: after it the client shows an empty mine.
			RecordedGame g = RecordedGame.load(name);
			VentFilter f = replay(g, VentFilter.Settings.DEFAULT, new StringBuilder(), Math.min(MineRules.ERUPTION_TICK, g.leftAt - 1));
			assertEquals(name, 0, f.resets());
		}
	}

	@Test
	public void seventhAndEighthGamesAreNeverContradicted() throws Exception
	{
		// Played with the advice on. In game 8 the stage 3 boulder spawned twice (the user walked
		// out of sight of it to check vents), which the stage count must not take as two stages.
		for (String name : new String[]{"/20261211T174806Z.tsv", "/20261211T183851Z.tsv"})
		{
			RecordedGame g = RecordedGame.load(name);
			StringBuilder report = new StringBuilder(name + ", default settings:\n");
			VentFilter f = replay(g, VentFilter.Settings.DEFAULT, report);
			System.out.print(report);
			assertEquals(name, 0, f.resets());
		}
		RecordedGame eighth = RecordedGame.load("/20261211T183851Z.tsv");
		assertEquals(5, eighth.stage[800]);
	}

	@Test
	public void thirdGameIsNeverContradicted() throws Exception
	{
		// The user left during stage 1 (up the rope at e=154), so the game ends there. It started
		// with chambers A and C both blocked.
		RecordedGame g = RecordedGame.load("/20261211T054053Z.tsv");
		StringBuilder report = new StringBuilder("Game 3 (left in stage 1), default settings:\n");
		VentFilter f = replay(g, VentFilter.Settings.DEFAULT, report, 150);
		System.out.print(report);
		assertEquals(0, f.resets());
		assertEquals(MineRules.CHAMBER_A | MineRules.CHAMBER_C, g.chambers[1]);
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
