package com.volcanicminemdp;

import com.volcanicminemdp.engine.MineRules;
import com.volcanicminemdp.engine.Rewards;
import com.volcanicminemdp.engine.LiveGame;
import com.volcanicminemdp.engine.VentFilter;
import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * Plays a recorded game through the plugin's own path (LiveGame, then Advice) and prints what the
 * overlay would have shown at each update and after each check or chamber change:
 * {@code ./gradlew replayAdvice -Ptrace=traces/<file>.tsv} (add {@code -Psteps} for whole plans).
 */
public final class AdviceReplay
{
	private AdviceReplay()
	{
	}

	public static void main(String[] args) throws Exception
	{
		boolean steps = args.length > 1 && args[1].equals("steps");
		List<String[]> lines = new ArrayList<>();
		try (BufferedReader r = Files.newBufferedReader(Paths.get(args[0]), StandardCharsets.UTF_8))
		{
			for (String line; (line = r.readLine()) != null; )
			{
				if (!line.isEmpty() && !line.startsWith("#"))
				{
					lines.add(line.split("\t"));
				}
			}
		}
		LiveGame live = new LiveGame(VentFilter.Settings.DEFAULT);
		int li = 0;
		int last = Integer.parseInt(lines.get(lines.size() - 1)[0]);
		int chambers = -1;
		int checked = 0;
		int stage = -1;
		for (int tick = Integer.parseInt(lines.get(0)[0]); tick <= last; tick++)
		{
			for (; li < lines.size() && Integer.parseInt(lines.get(li)[0]) == tick; li++)
			{
				feed(live, lines.get(li));
			}
			live.advanceTo(tick);
			if (!live.tracking())
			{
				continue;
			}
			int e = live.elapsed();
			int ch = live.chambers();
			int ck = 0;
			for (int v = 0; v < 3; v++)
			{
				ck |= live.filter().checked(v) ? 1 << v : 0;
			}
			boolean update = e > 0 && e % 25 == 0 && e <= 925;
			boolean open = e <= MineRules.LAST_UPDATE_TICK || live.stage() > Rewards.STAGES;
			if (e >= 1 && e < MineRules.ERUPTION_TICK && open && (update || ch != chambers || ck != checked || live.stage() != stage))
			{
				stage = live.stage();
				chambers = ch;
				checked = ck;
				Advice a = Advice.work(live.snapshot(), ch);
				System.out.printf("e=%3d %s stab %3d ch %d stage %d/%2d  risk %3.0f%%  %s%s  [%s %s %s] worth %.0f early %.0f%% rescued %.0f%% %s%n",
					e, Advice.clock(e), live.stability(), ch, live.stage(), live.hitsLeft(), 100 * a.driftRisk,
					a.leaveNow ? "LEAVE NOW " : "", a.next, a.vents[0], a.vents[1], a.vents[2], a.value, 100 * a.early, 100 * a.rescued, a.leaveRule);
				if (steps)
				{
					for (String s : a.steps)
					{
						System.out.println("        " + s);
					}
				}
			}
		}
	}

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
		else if (f.length >= 4 && f[1].equals("npc+"))
		{
			int id = Integer.parseInt(f[3]);
			if (id >= 7808 && id <= 7816 && id % 2 == 0)
			{
				live.stageDone(tick, LiveGame.stageFinishedBy(id));
			}
		}
	}
}
