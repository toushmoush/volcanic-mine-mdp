package com.volcanicminemdp;

import com.volcanicminemdp.engine.LiveGame;
import com.volcanicminemdp.engine.MineRules;
import com.volcanicminemdp.engine.Plan;
import com.volcanicminemdp.engine.PlayerModel;
import com.volcanicminemdp.engine.Planner;
import com.volcanicminemdp.engine.Risk;
import com.volcanicminemdp.engine.VentFilter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** What the overlay shows, worked out on the planning thread from one snapshot of the game. */
final class Advice
{
	/** Ticks since the game started, when this was worked out. */
	final int elapsed;
	final int stability;
	/** Chance stability falls below the safety floor by the end of the half if nothing changes. */
	final double driftRisk;
	final boolean firstHalf;
	/** For each vent: its value if checked, else a 90% range, e.g. "55-70". */
	final String[] vents;
	/** The recommended plan, a line per step. */
	final List<String> steps;
	/** The next thing to do, short. */
	final String next;
	final boolean leaveNow;
	final double value;
	final double early;
	final double rescued;
	final String leaveRule;

	private Advice(int elapsed, int stability, double driftRisk, String[] vents, List<String> steps, String next,
		boolean leaveNow, double value, double early, double rescued, String leaveRule)
	{
		this.next = next;
		this.elapsed = elapsed;
		this.stability = stability;
		this.driftRisk = driftRisk;
		this.firstHalf = elapsed < MineRules.REROLL_TICK;
		this.vents = vents;
		this.steps = Collections.unmodifiableList(steps);
		this.leaveNow = leaveNow;
		this.value = value;
		this.early = early;
		this.rescued = rescued;
		this.leaveRule = leaveRule;
	}

	/** Plans from a snapshot: slow (a second or two), so never on the client thread. */
	static Advice work(LiveGame.Snapshot s, int chambers)
	{
		VentFilter belief = s.belief;
		Planner.Settings settings = Planner.Settings.DEFAULT;
		Risk.Result drift = Risk.evaluate(belief, chambers);
		Planner.Recommendation r = Planner.plan(belief, s.progress, PlayerModel.TRACE_2, settings);
		Planner.Option best = r.best();

		String[] vents = new String[3];
		for (int v = 0; v < 3; v++)
		{
			int[] range = belief.credibleInterval(v, 0.9);
			vents[v] = belief.checked(v) || range[0] == range[1] ? Integer.toString(range[0]) : range[0] + "-" + range[1];
		}

		List<String> steps = new ArrayList<>();
		for (Plan.Choice c : best.plan.choices())
		{
			steps.add(c.start >= 0 ? brief(c.option.toString()) + ", go at " + clock(c.start) : brief(c.option.toString()));
		}
		if (steps.isEmpty())
		{
			steps.add("keep mining");
		}
		String next = steps.get(0) + (best.branches.isEmpty() ? "" : ", then decide");
		if (!best.branches.isEmpty())
		{
			steps.add("then, by what you see:");
			List<String> d = best.decisions();
			for (int i = 0; i < Math.min(3, d.size()); i++)
			{
				steps.add("  " + d.get(i));
			}
		}
		steps.add("out: " + brief(best.plan.exit().toString()));
		boolean leaveNow = best == r.leaveNow;
		String rule = best.rule == null || best.rule == Planner.LeaveRule.NEVER ? "" : best.rule.toString();
		return new Advice(belief.elapsed(), belief.stability(), drift.below(settings.safetyFloor), vents, steps, next,
			leaveNow, best.value, best.early, best.rescued, rule);
	}

	/**
	 * A trip's name, short: without where its times came from, without "from stage k" (it starts
	 * from the boulder, wherever that is), and "after stage k ... on the way" as "when stage k is
	 * done: ...".
	 */
	static String brief(String trip)
	{
		String s = trip.replaceAll(" \\([^)]*\\)$", "");
		s = s.replaceFirst("^from stage \\d: ", "");
		s = s.replaceFirst("^after stage (\\d): (.*?)( on the way)?$", "when stage $1 is done: $2");
		return s;
	}

	/** A game tick as the time left on the game's own timer (1000 ticks from the start), m:ss. */
	static String clock(int elapsed)
	{
		int seconds = (int) Math.round(Math.max(0, 1000 - elapsed) * 0.6);
		return String.format("%d:%02d left", seconds / 60, seconds % 60);
	}
}
