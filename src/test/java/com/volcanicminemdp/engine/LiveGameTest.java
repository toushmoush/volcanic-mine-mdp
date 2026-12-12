package com.volcanicminemdp.engine;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

/**
 * Recorded games fed to {@link LiveGame} line by line, as the plugin feeds it, must give the same
 * progress and the same filter as the replay of the whole trace at every tick.
 */
public class LiveGameTest
{

	@Test
	public void followsEveryRecordedGameAsTheReplayDoes() throws Exception
	{
		for (String name : RecordedGame.allTraces())
		{
			RecordedGame g = RecordedGame.load(name);
			List<String[]> lines = lines(name);
			LiveGame live = new LiveGame(VentFilter.Settings.DEFAULT, PlayerModel.TRACE_2);
			VentFilter reference = VentFilter.atGameStart(VentFilter.Settings.DEFAULT);
			int first = Integer.parseInt(lines.get(0)[0]);
			int last = Integer.parseInt(lines.get(lines.size() - 1)[0]);
			int li = 0;
			int compared = 0;
			for (int tick = first; tick <= Math.min(last, g.t0 + MineRules.ERUPTION_TICK); tick++)
			{
				boolean left = false;
				for (; li < lines.size() && Integer.parseInt(lines.get(li)[0]) == tick; li++)
				{
					left |= leaves(lines.get(li));
					feed(live, lines.get(li));
				}
				if (left)
				{
					break; // the plugin drops the game when the player leaves
				}
				live.advanceTo(tick);
				int e = tick - g.t0;
				if (e < 1)
				{
					continue;
				}
				reference.advance(g.chambers[e], g.earthquake[e], g.ventA[e], g.ventB[e], g.ventC[e], g.stability[e], g.beast[e]);
				String at = name + " e=" + e;
				assertEquals(at, e, live.elapsed());
				Progress p = live.progress();
				assertArrayEquals(at, new int[]{g.points[e], g.flips[e], g.chambers[e], g.stage[e], g.hitsLeft[e]},
					new int[]{p.points, p.flipsUsed, p.chambers, p.stage, p.hitsLeft});
				assertEquals(at, reference.stability(), live.filter().stability());
				assertEquals(at, reference.candidates(), live.filter().candidates());
				compared++;
			}
			assertEquals(name, 0, live.filter().resets());
			assertTrue(name + " compared " + compared, compared > 50);
		}
	}

	@Test
	public void aSnapshotIsUnaffectedByLaterTicks() throws Exception
	{
		String name = "/20261211T023317Z.tsv";
		List<String[]> lines = lines(name);
		LiveGame live = new LiveGame(VentFilter.Settings.DEFAULT, PlayerModel.TRACE_2);
		LiveGame.Snapshot s = null;
		int at = -1;
		for (String[] f : lines)
		{
			int tick = Integer.parseInt(f[0]);
			live.advanceTo(tick - 1);
			feed(live, f);
			if (s == null && live.elapsed() >= 300)
			{
				s = live.snapshot();
				at = live.elapsed();
			}
		}
		assertEquals(at, s.belief.elapsed());
		assertTrue(live.elapsed() > at + 100);
	}

	private static boolean leaves(String[] f)
	{
		return f.length >= 4 && f[1].equals("var") && f[2].equals("phase") && f[3].equals("0");
	}

	/** Feeds one trace line as the plugin would. */
	private static void feed(LiveGame live, String[] f)
	{
		int tick = Integer.parseInt(f[0]);
		if (f.length >= 4 && (f[1].equals("var") || f[1].equals("var0")))
		{
			int v = Integer.parseInt(f[3]);
			switch (f[2])
			{
				case "phase":
					if (v == LiveGame.PHASE_GAME)
					{
						live.started(tick);
					}
					break;
				case "ventA":
					live.vent(tick, 0, v);
					break;
				case "ventB":
					live.vent(tick, 1, v);
					break;
				case "ventC":
					live.vent(tick, 2, v);
					break;
				case "chamberStatus":
					live.chambers(tick, v);
					break;
				case "stability":
					live.stability(tick, v);
					break;
				case "points":
					live.points(tick, v);
					break;
				default:
					break;
			}
		}
		else if (f.length >= 4 && f[1].equals("chat"))
		{
			if (f[3].contains("A sudden earthquake strikes the cavern!"))
			{
				live.earthquake(tick);
			}
			if (f[3].startsWith("You chip off a part of the boulder") || f[3].startsWith("You mine out one"))
			{
				live.chip(tick);
			}
		}
		else if (f.length >= 4 && (f[1].equals("npc+") || f[1].equals("npc-")))
		{
			int id = Integer.parseInt(f[3]);
			boolean in = f[1].equals("npc+");
			if (in && id >= 7808 && id <= 7816 && id % 2 == 0)
			{
				live.stageDone(tick, LiveGame.stageFinishedBy(id));
			}
			if (id == 7817)
			{
				int index = Integer.parseInt(f[2]);
				if (in)
				{
					live.beastSpawned(tick, index);
				}
				else
				{
					live.beastDespawned(tick, index);
				}
			}
		}
		else if (f.length >= 2 && f[1].equals("load"))
		{
			live.reloaded(tick);
		}
	}

	private static List<String[]> lines(String resource) throws Exception
	{
		List<String[]> out = new ArrayList<>();
		try (InputStream in = LiveGameTest.class.getResourceAsStream(resource))
		{
			BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
			for (String line; (line = r.readLine()) != null; )
			{
				if (!line.isEmpty() && !line.startsWith("#"))
				{
					out.add(line.split("\t"));
				}
			}
		}
		return out;
	}
}
