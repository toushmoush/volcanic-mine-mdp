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
		if (s.progress.boulderDone())
		{
			// Nothing left to mine: every tick out sooner starts the next game sooner. Not red like
			// LEAVE NOW: it is the end of a good game, not an escape.
			double risk = belief.elapsed() <= MineRules.LAST_UPDATE_TICK ? Risk.evaluate(belief, chambers).below(settings.safetyFloor) : 0;
			List<String> done = new ArrayList<>();
			done.add("Boulder done: head out");
			return new Advice(belief.elapsed(), belief.stability(), risk, ventsShown(belief), done, done.get(0), false, 0, 0, 0, "");
		}
		Risk.Result drift = Risk.evaluate(belief, chambers);
		Planner.Recommendation r = Planner.plan(belief, s.progress, PlayerModel.TRACE_2, settings);
		Planner.Option best = r.best();

		String[] vents = ventsShown(belief);

		List<String> steps = new ArrayList<>();
		// The chambers, moved on past each trip's changes, and the vents seen, for the wording.
		int[] state = {chambers, -1, -1, -1, -1};
		for (int v = 0; v < 3; v++)
		{
			state[1 + v] = belief.checked(v) ? belief.credibleInterval(v, 0.9)[0] : -1;
		}
		boolean[] checked = new boolean[3];
		for (int v = 0; v < 3; v++)
		{
			checked[v] = belief.checked(v);
		}
		// In the order they are made: the plan lists them as chosen, which need not be.
		for (Plan.Choice c : Planner.inOrder(s.progress, PlayerModel.TRACE_2, best.plan, belief.elapsed(), checked, settings))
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

	/** For each vent: its value if checked, else a 90% range, e.g. "55-70". */
	private static String[] ventsShown(VentFilter belief)
	{
		String[] vents = new String[3];
		for (int v = 0; v < 3; v++)
		{
			int[] range = belief.credibleInterval(v, 0.9);
			vents[v] = belief.checked(v) || range[0] == range[1] ? Integer.toString(range[0]) : range[0] + "-" + range[1];
		}
		return vents;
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
	 * Rewrites a trip's stops as the player reads them in play:
	 * <ul>
	 * <li>"rock" goes: the player knows a block needs one, and one serves every flip.</li>
	 * <li>A check of a vent already seen this half goes: the display keeps it.</li>
	 * <li>The last change to a chamber whose vent the trip has just checked is made only if the
	 * check says so (the planner scores it that way), and not when the vent is within
	 * {@link ChamberPlan#NEAR_HALF} of 50. With the chamber's status known it reads as its one
	 * action: a blocked chamber's vent rises, so "unblock B if over 60"; an open one's falls, so
	 * "block B if under 40". Without it, "fix B unless 40-60".</li>
	 * <li>Other changes name their action ("block B"), marked "(for points)" when they would drive
	 * a seen vent away from 50, and two or more of one chamber in a row read "flip B (x4)".</li>
	 * </ul>
	 * {@code chambers}, if given, is {status, vent A, B, C seen this half or -1, vent moves until
	 * the trip}, and its status is moved on past the trip's changes.
	 */
	static String ifNeeded(String trip, int[] chambers)
	{
		List<String[]> parts = new ArrayList<>(); // {lead-in, stop}
		String[] split = trip.split(", ");
		for (int i = 0; i < split.length; i++)
		{
			String stop = bare(split[i]);
			parts.add(new String[]{split[i].substring(0, split[i].length() - stop.length()), stop});
		}
		// "block, unblock, block, unblock B": every change names its chamber.
		for (int i = parts.size() - 2; i >= 0; i--)
		{
			java.util.regex.Matcher m = CHANGE.matcher(parts.get(i + 1)[1]);
			if (parts.get(i)[1].matches("block|unblock") && m.matches())
			{
				parts.get(i)[1] += " " + m.group(2);
			}
		}
		for (int i = 0; i < parts.size(); i++)
		{
			String stop = parts.get(i)[1];
			boolean seen = false;
			if (chambers != null && stop.matches("check [ABC](?: and [ABC])*\\b.*"))
			{
				// Leave out vents seen this half.
				String tail = stop.replaceFirst("^check [ABC](?: and [ABC])*", "");
				List<String> left = new ArrayList<>();
				for (String v : stop.substring(6, stop.length() - tail.length()).split(" and "))
				{
					int k = 1 + v.charAt(0) - 'A';
					if (chambers.length <= k || chambers[k] < 0)
					{
						left.add(v);
					}
				}
				seen = left.isEmpty() && parts.size() > 1;
				stop = seen ? "" : left.isEmpty() ? stop : "check " + String.join(" and ", left) + tail;
			}
			if (stop.equals("rock") || seen)
			{
				if (i + 1 < parts.size())
				{
					parts.get(i + 1)[0] = parts.get(i)[0] + parts.get(i + 1)[0];
				}
				parts.remove(i--);
				continue;
			}
			parts.get(i)[1] = stop;
		}

		int[] conditional = {-1, -1, -1};
		for (int v = 0; v < 3; v++)
		{
			char letter = (char) ('A' + v);
			int checked = -1;
			for (int i = 0; i < parts.size(); i++)
			{
				String p = parts.get(i)[1];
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
		int[] plainOf = new int[parts.size()]; // the chamber of a plain change, else -1
		java.util.Arrays.fill(plainOf, -1);
		for (int i = 0; i < parts.size(); i++)
		{
			String p = parts.get(i)[1];
			java.util.regex.Matcher f = FLIP.matcher(p);
			if (f.matches())
			{
				if (chambers != null && Integer.parseInt(f.group(2)) % 2 == 1)
				{
					chambers[0] ^= 1 << f.group(1).charAt(0) - 'A';
				}
				continue;
			}
			java.util.regex.Matcher m = CHANGE.matcher(p);
			if (!m.matches())
			{
				continue;
			}
			int v = m.group(2).charAt(0) - 'A';
			int bit = 1 << v;
			if (conditional[v] == i)
			{
				parts.get(i)[1] = (chambers == null ? "fix " + m.group(2) + " unless " + low + "-" + high
					: (chambers[0] & bit) != 0 ? "unblock " + m.group(2) + " if over " + high
					: "block " + m.group(2) + " if under " + low) + m.group(3);
				continue; // made or not, by what is seen: the status after it is not known here
			}
			plainOf[i] = v;
			if (chambers != null)
			{
				boolean block = m.group(1).equals("block") || m.group(1).equals("fix") && (chambers[0] & bit) == 0;
				if (m.group(1).equals("fix"))
				{
					// With the vent seen and the trip's time known, a change that drives the vent
					// away from 50 then is a flip for its points.
					int vent = chambers.length > 4 && chambers[4] >= 0 ? drift(chambers[1 + v], (chambers[0] & bit) != 0, chambers[4]) : -1;
					boolean away = vent >= 0 && (block ? vent > 50 : vent < 50);
					parts.get(i)[1] = (block ? "block " : "unblock ") + m.group(2) + m.group(3) + (away ? " (for points)" : "");
				}
				chambers[0] = block ? chambers[0] | bit : chambers[0] & ~bit;
			}
		}

		// Runs of plain changes of one chamber: "flip B (x4)", with the run's last ending.
		List<String> out = new ArrayList<>();
		for (int i = 0; i < parts.size(); )
		{
			int j = i + 1;
			while (plainOf[i] >= 0 && j < parts.size() && plainOf[j] == plainOf[i] && parts.get(j)[0].isEmpty())
			{
				j++;
			}
			if (j - i >= 2)
			{
				java.util.regex.Matcher m = CHANGE.matcher(parts.get(j - 1)[1].replace(" (for points)", ""));
				m.matches();
				out.add(parts.get(i)[0] + "flip " + m.group(2) + " (x" + (j - i) + ")" + m.group(3));
			}
			else
			{
				out.add(parts.get(i)[0] + parts.get(i)[1]);
			}
			i = j;
		}
		return String.join(", ", out);
	}

	private static final java.util.regex.Pattern FLIP = java.util.regex.Pattern.compile("^flip ([ABC]) \\(x(\\d+)\\)(.*)$");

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
