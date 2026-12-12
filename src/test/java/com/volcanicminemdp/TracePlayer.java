package com.volcanicminemdp;

import com.volcanicminemdp.engine.LiveGame;
import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Reads a recorder trace and feeds it to a {@link LiveGame} as the plugin does. */
final class TracePlayer
{
	private TracePlayer()
	{
	}

	/** The trace's lines, split on tabs, without blanks and comments. */
	static List<String[]> read(Path trace) throws IOException
	{
		List<String[]> lines = new ArrayList<>();
		try (BufferedReader r = Files.newBufferedReader(trace, StandardCharsets.UTF_8))
		{
			for (String line; (line = r.readLine()) != null; )
			{
				if (!line.isEmpty() && !line.startsWith("#"))
				{
					lines.add(line.split("\t"));
				}
			}
		}
		return lines;
	}

	/** Feeds one line, as the plugin feeds what the client shows. */
	static void feed(LiveGame live, String[] f)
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
}
