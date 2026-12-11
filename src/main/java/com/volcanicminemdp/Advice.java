package com.volcanicminemdp;

import com.volcanicminemdp.engine.ChamberPlan;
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
		// The chambers, moved on past each trip's changes, and the vents seen, for the wording.
		int[] state = {chambers, -1, -1, -1, -1};
		for (int v = 0; v < 3; v++)
		{
			state[1 + v] = belief.checked(v) ? belief.credibleInterval(v, 0.9)[0] : -1;
		}
		for (Plan.Choice c : best.plan.choices())
		{
			state[4] = c.start >= 0 ? Math.max(0, (c.start - belief.elapsed()) / MineRules.MOVE_PERIOD) : -1;
			String name = brief(c.option.toString(), state);
			steps.add(c.start >= 0 ? name + ", go at " + clock(c.start) : name);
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

	static String brief(String trip)
	{
		return brief(trip, null);
	}

	/**
	 * A trip's name, short: without where its times came from, without "from stage k" (it starts
	 * from the boulder, wherever that is), and "after stage k ... on the way" as "when stage k is
	 * done: ...". {@code chambers}, if given, holds the chamber status when the trip starts and is
	 * moved on past its changes, so a fix made only if needed can name its one action.
	 */
	static String brief(String trip, int[] chambers)
	{
		String s = ifNeeded(trip.replaceAll(" \\([^)]*\\)$", ""), chambers);
		s = s.replaceFirst("^from stage \\d: ", "");
		s = s.replaceFirst("^after stage (\\d): (.*?)( on the way)?$", "when stage $1 is done: $2");
		return s;
	}

	private static final java.util.regex.Pattern CHANGE = java.util.regex.Pattern.compile("^(block|unblock|fix) ([ABC])\\b(.*)$");

	/**
	 * The last change to a chamber whose vent the trip has just checked is made only if the check
	 * says so (the planner scores it that way), and not when the vent is within
	 * {@link ChamberPlan#NEAR_HALF} of 50. With the chamber's status known it reads as its one
	 * action: a blocked chamber's vent rises, so "unblock B if over 60"; an open one's falls, so
	 * "block B if under 40". Without it, "fix B unless 40-60".
	 */
	static String ifNeeded(String trip, int[] chambers)
	{
		String[] parts = trip.split(", ");
		int[] conditional = {-1, -1, -1};
		for (int v = 0; v < 3; v++)
		{
			char letter = (char) ('A' + v);
			int checked = -1;
			for (int i = 0; i < parts.length; i++)
			{
				String p = bare(parts[i]);
				if (checked < 0 && p.matches("check [ABC](?: and [ABC])*\\b.*") && p.replaceFirst(" on the way$", "").indexOf(letter) >= 0)
				{
					checked = i;
				}
				java.util.regex.Matcher m = CHANGE.matcher(p);
				if (checked >= 0 && i > checked && m.matches() && m.group(2).charAt(0) == letter)
				{
					conditional[v] = i;
				}
			}
		}
		int low = 50 - ChamberPlan.NEAR_HALF;
		int high = 50 + ChamberPlan.NEAR_HALF;
		for (int i = 0; i < parts.length; i++)
		{
			String p = bare(parts[i]);
			java.util.regex.Matcher m = CHANGE.matcher(p);
			if (!m.matches())
			{
				continue;
			}
			int v = m.group(2).charAt(0) - 'A';
			int bit = 1 << v;
			String prefix = parts[i].substring(0, parts[i].length() - p.length());
			if (conditional[v] == i)
			{
				String what = chambers == null ? "fix " + m.group(2) + " unless " + low + "-" + high
					: (chambers[0] & bit) != 0 ? "unblock " + m.group(2) + " if over " + high
					: "block " + m.group(2) + " if under " + low;
				parts[i] = prefix + what + m.group(3);
				continue; // made or not, by what is seen: the status after it is not known here
			}
			if (chambers != null)
			{
				boolean block = m.group(1).equals("block") || m.group(1).equals("fix") && (chambers[0] & bit) == 0;
				if (m.group(1).equals("fix"))
				{
					// A plain change names its action; with the vent seen and the trip's time known,
					// one that drives it away from 50 then is a flip for its points.
					int vent = chambers.length > 4 && chambers[4] >= 0 ? drift(chambers[1 + v], (chambers[0] & bit) != 0, chambers[4]) : -1;
					boolean away = vent >= 0 && (block ? vent > 50 : vent < 50);
					parts[i] = prefix + (block ? "block " : "unblock ") + m.group(2) + m.group(3) + (away ? " (for points)" : "");
				}
				chambers[0] = block ? chambers[0] | bit : chambers[0] & ~bit;
			}
		}
		return String.join(", ", parts);
	}

	/**
	 * Where a seen vent (-1 if not) will be after {@code moves} vent moves with its chamber as is:
	 * up if blocked, down if open, 1 a move inside 41-59 and 2 outside. Ignores the slowing of B
	 * and C by the others: a rough guide for wording only.
	 */
	static int drift(int vent, boolean blocked, int moves)
	{
		if (vent < 0)
		{
			return -1;
		}
		for (int i = 0; i < moves; i++)
		{
			int step = vent >= 41 && vent <= 59 ? 1 : 2;
			vent = Math.max(0, Math.min(100, vent + (blocked ? step : -step)));
		}
		return vent;
	}

	/** A part of a trip's name without its "start: " or "after stage 3: " lead-in. */
	private static String bare(String part)
	{
		return part.replaceFirst("^[a-z ]*[0-9]?: ", "");
	}

	/** A game tick as the time left on the game's own timer (1000 ticks from the start), m:ss. */
	static String clock(int elapsed)
	{
		int seconds = (int) Math.round(Math.max(0, 1000 - elapsed) * 0.6);
		return String.format("%d:%02d left", seconds / 60, seconds % 60);
	}
}
