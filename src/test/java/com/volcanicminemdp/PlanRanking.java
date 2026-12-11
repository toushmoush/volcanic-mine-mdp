package com.volcanicminemdp;

import com.volcanicminemdp.engine.LiveGame;
import com.volcanicminemdp.engine.Plan;
import com.volcanicminemdp.engine.Planner;
import com.volcanicminemdp.engine.PlayerModel;
import com.volcanicminemdp.engine.VentFilter;
import java.nio.file.Paths;
import java.util.List;

/**
 * Why the planner chose what it did at one moment of a recorded game: plays the trace through
 * {@link LiveGame} to elapsed tick {@code at} and prints the best plans with their values, how
 * often they leave early, and their steps as the overlay words them:
 * {@code ./gradlew rankPlans -Ptrace=traces/<file>.tsv -Pat=539} (add {@code -Ptop=20}).
 */
public final class PlanRanking
{
	private PlanRanking()
	{
	}

	public static void main(String[] args) throws Exception
	{
		int at = Integer.parseInt(args[1]);
		int top = args.length > 2 && !args[2].isEmpty() ? Integer.parseInt(args[2]) : 10;
		List<String[]> lines = TracePlayer.read(Paths.get(args[0]));
		LiveGame live = new LiveGame(VentFilter.Settings.DEFAULT, PlayerModel.TRACE_2);
		int li = 0;
		for (int tick = Integer.parseInt(lines.get(0)[0]); li < lines.size(); tick++)
		{
			for (; li < lines.size() && Integer.parseInt(lines.get(li)[0]) == tick; li++)
			{
				TracePlayer.feed(live, lines.get(li));
			}
			live.advanceTo(tick);
			if (live.tracking() && live.elapsed() == at)
			{
				print(live, top);
				return;
			}
		}
		System.out.println("the game never reached elapsed tick " + at);
	}

	private static void print(LiveGame live, int top)
	{
		LiveGame.Snapshot s = live.snapshot();
		VentFilter belief = s.belief;
		System.out.printf("e=%d %s  stability %d  chambers %d  stage %d, %d hits left%n", belief.elapsed(),
			Advice.clock(belief.elapsed()), live.stability(), live.chambers(), live.stage(), live.hitsLeft());
		Planner.Settings settings = Planner.Settings.DEFAULT;
		Planner.Recommendation r = Planner.plan(belief, s.progress, s.model, settings);
		boolean[] checked = {belief.checked(0), belief.checked(1), belief.checked(2)};
		int[] seen = new int[3];
		for (int v = 0; v < 3; v++)
		{
			seen[v] = checked[v] ? belief.credibleInterval(v, 0.9)[0] : -1;
		}
		for (int i = 0; i < Math.min(top, r.ranked.size()); i++)
		{
			show(String.valueOf(i + 1), r.ranked.get(i), s, live.chambers(), checked, seen, settings);
		}
		show("stay", r.stay, s, live.chambers(), checked, seen, settings);
		show("leave now", r.leaveNow, s, live.chambers(), checked, seen, settings);
	}

	private static void show(String rank, Planner.Option o, LiveGame.Snapshot s, int chambers, boolean[] checked, int[] seen,
		Planner.Settings settings)
	{
		System.out.printf("%-9s %6.0f  points %5.0f  early %5.1f%%  risk %.4f  leave %d%s%n", rank, o.value, o.points,
			100 * o.early, o.risk, o.leave, o.branches.isEmpty() ? "" : "  (check plan)");
		Advice.Wording w = new Advice.Wording(chambers, checked, seen, s.belief.elapsed());
		for (Plan.Step step : Planner.steps(s.progress, s.model, o.plan, s.belief.elapsed(), checked, settings))
		{
			String name = Advice.describe(step.choice.option, step.ticks, step.ifNeeded, w);
			System.out.println("            " + name + (step.choice.start >= 0 ? ", go at e=" + step.choice.start : ""));
		}
		System.out.println("            out: " + Advice.describeExit(o.plan.exit()) + (o.rule == null ? "" : "; " + o.rule));
	}
}
