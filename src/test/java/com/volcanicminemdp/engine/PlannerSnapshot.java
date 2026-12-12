package com.volcanicminemdp.engine;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;

/**
 * The planner's numbers on every recorded game, for comparing across commits rather than holding
 * to thresholds: at the start, and at the re-roll for games that reached it, the best plan's value
 * and how often it leaves early, the best check plan's, staying's, and leaving now's. Writes
 * {@code snapshots/planner.tsv}: {@code ./gradlew plannerSnapshot}, then commit it with the change
 * that moved it, so the diff shows how.
 */
public final class PlannerSnapshot
{
	private PlannerSnapshot()
	{
	}

	public static void main(String[] args) throws IOException
	{
		List<String> out = new ArrayList<>();
		out.add("# ./gradlew plannerSnapshot: the planner at moments of each recorded game (values in XP,"
			+ " with time saved; early = share of runs leaving early)");
		out.add(String.join("\t", "game", "e", "best", "best early", "check", "check early", "stay", "stay early",
			"leave now", "best plan"));
		for (String name : RecordedGame.allTraces())
		{
			RecordedGame g = RecordedGame.load(name);
			for (int e : new int[]{1, MineRules.REROLL_TICK})
			{
				if (e >= g.leftAt)
				{
					continue;
				}
				out.add(row(name.substring(1, name.length() - 4), g, e));
				System.out.println(out.get(out.size() - 1));
			}
		}
		Path file = Paths.get("snapshots", "planner.tsv");
		Files.createDirectories(file.getParent());
		Files.write(file, out, StandardCharsets.UTF_8);
		System.out.println("wrote " + file);
	}

	private static String row(String game, RecordedGame g, int e)
	{
		VentFilter f = VentFilter.atGameStart(VentFilter.Settings.DEFAULT);
		for (int t = 1; t <= e; t++)
		{
			f.advance(g.chambers[t], g.earthquake[t], g.ventA[t], g.ventB[t], g.ventC[t], g.stability[t], g.beast[t]);
		}
		Progress p = new Progress(g.points[e], g.flips[e], g.chambers[e], g.stage[e], g.hitsLeft[e], 0);
		Planner.Recommendation r = Planner.plan(f, p, PlayerModel.TRACE_2, Planner.Settings.DEFAULT);
		Planner.Option best = r.best();
		Planner.Option check = r.ranked.stream().filter(o -> !o.branches.isEmpty()).findFirst().orElse(null);
		return String.join("\t", game, String.valueOf(e), xp(best), pct(best), check == null ? "-" : xp(check),
			check == null ? "-" : pct(check), xp(r.stay), pct(r.stay), xp(r.leaveNow), best.plan.toString());
	}

	private static String xp(Planner.Option o)
	{
		return String.format("%.0f", o.value);
	}

	private static String pct(Planner.Option o)
	{
		return String.format("%.0f%%", 100 * o.early);
	}
}
