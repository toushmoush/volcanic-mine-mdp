package com.volcanicminemdp;

import com.volcanicminemdp.engine.ChamberPlan;
import com.volcanicminemdp.engine.LiveGame;
import com.volcanicminemdp.engine.MineRules;
import com.volcanicminemdp.engine.Plan;
import com.volcanicminemdp.engine.Planner;
import com.volcanicminemdp.engine.Risk;
import com.volcanicminemdp.engine.TripOption;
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
	/**
	 * The last tick to stop mining and still be out (-1 if none): from then the overlay says LEAVE
	 * NOW by itself, since after the last update nothing is re-planned until the boulder is done.
	 */
	final int leaveBy;
	/** The advised plan's {@link Planner.Option#shape}, so the next plan can keep to it (null if none). */
	final String shape;

	private Advice(int elapsed, int stability, double driftRisk, String[] vents, List<String> steps, String next,
		boolean leaveNow, double value, double early, double rescued, String leaveRule, int leaveBy, String shape)
	{
		this.leaveBy = leaveBy;
		this.shape = shape;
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

	/**
	 * Plans from a snapshot: slow (a second or two), so never on the client thread. {@code previous}
	 * is the advice shown until now, or null: its plan is kept while it is within
	 * {@link Planner.Recommendation#MARGIN} of the best (see {@link Planner.Recommendation#choose}).
	 */
	static Advice work(LiveGame.Snapshot s, int chambers, Advice previous)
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
			return new Advice(belief.elapsed(), belief.stability(), risk, ventsShown(belief), done, done.get(0), false, 0, 0, 0, "",
				-1, null);
		}
		Risk.Result drift = Risk.evaluate(belief, chambers);
		Planner.Recommendation r = Planner.plan(belief, s.progress, s.model, settings);
		Planner.Option best = r.choose(previous == null || previous.elapsed > belief.elapsed() ? null : previous.shape);

		String[] vents = ventsShown(belief);

		List<String> steps = new ArrayList<>();
		boolean[] checked = new boolean[3];
		int[] seen = {-1, -1, -1};
		for (int v = 0; v < 3; v++)
		{
			checked[v] = belief.checked(v);
			seen[v] = checked[v] ? belief.credibleInterval(v, 0.9)[0] : -1;
		}
		Wording w = new Wording(chambers, checked, seen, belief.elapsed());
		// In the order they are made: the plan lists them as chosen, which need not be.
		for (Plan.Step step : Planner.steps(s.progress, s.model, best.plan, belief.elapsed(), checked, settings))
		{
			Plan.Choice c = step.choice;
			String name = describe(c.option, step.ticks, step.ifNeeded, w);
			steps.add(c.start >= 0 ? name + ", go at " + clock(c.start) : name);
		}
		boolean leaveNow = best == r.leaveNow;
		int leaveBy = leaveNow ? belief.elapsed() : Planner.deadline(s.progress, s.model, best.plan, belief.elapsed(), checked);
		if (leaveNow)
		{
			steps.clear();
			steps.add("leave now");
		}
		else if (steps.isEmpty())
		{
			// Near the end, when to go: in the last stretch nothing is re-planned to say so.
			steps.add(leaveBy - belief.elapsed() <= SAY_LEAVE_BY ? "keep mining, out at " + clock(leaveBy) : "keep mining");
		}
		String next = steps.get(0) + (best.branches.isEmpty() ? "" : ", then decide");
		if (!best.branches.isEmpty())
		{
			steps.add("then, by what you see:");
			List<String> d = best.decisions();
			for (int i = 0; i < Math.min(3, d.size()); i++)
			{
				steps.add("  " + tidy(d.get(i)));
			}
		}
		steps.add("out: " + describeExit(best.plan.exit()) + (leaveNow ? "" : ", by " + clock(leaveBy)));
		String rule = best.rule == null || best.rule == Planner.LeaveRule.NEVER ? "" : best.rule.toString();
		return new Advice(belief.elapsed(), belief.stability(), drift.below(settings.safetyFloor), vents, steps, next,
			leaveNow, best.value, best.early, best.rescued, rule, leaveBy, best.shape());
	}

	/** Ticks before the deadline from which "keep mining" says when to go: 1:30. */
	static final int SAY_LEAVE_BY = 150;

	/** Whether the overlay should say LEAVE NOW at elapsed tick {@code now}. */
	boolean leaveNowAt(int now)
	{
		return leaveNow || leaveBy >= 0 && now >= leaveBy;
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

	/**
	 * What the wording carries from one trip to the next: the chambers (moved on past each plain
	 * change), which vents are known this half (seen already, or checked by an earlier stop), the
	 * value of those seen already (-1 if not), and the tick the advice is for.
	 */
	static final class Wording
	{
		int chambers;
		final boolean[] known;
		final int[] seen;
		final int now;

		Wording(int chambers, boolean[] known, int[] seen, int now)
		{
			this.chambers = chambers;
			this.known = known.clone();
			this.seen = seen.clone();
			this.now = now;
		}
	}

	/**
	 * A trip as the player reads it in play, written from its stops (not its name):
	 * <ul>
	 * <li>A check of a vent already known this half is left out: the display keeps it. Checks in a
	 * row read "check B and C".</li>
	 * <li>A change the planner makes only if the trip's own check says so ({@code ifNeeded}) names
	 * its one action from the chamber's status: a blocked chamber's vent rises, so "unblock B if
	 * over 60"; an open one's falls, "block B if under 40" (not within
	 * {@link ChamberPlan#NEAR_HALF} of 50).</li>
	 * <li>Other changes name their action ("block B"); two or more of one chamber in a row read
	 * "flip B (x4)"; a single one that would drive a seen vent away from 50 at its tick is marked
	 * "(for points)".</li>
	 * <li>No "rock": the player knows a block needs one, and one serves every flip.</li>
	 * <li>Stops already behind the player ({@code ticks[i] < 0}) are left out.</li>
	 * </ul>
	 * {@code ticks} and {@code ifNeeded} may be null (stop times unknown, no conditional changes).
	 */
	static String describe(TripOption o, int[] ticks, boolean[] ifNeeded, Wording w)
	{
		List<String> parts = new ArrayList<>();
		List<Integer> checks = new ArrayList<>();
		int runVent = -1;
		int runLength = 0;
		String single = null;
		for (int i = 0; i <= o.stops(); i++)
		{
			boolean end = i == o.stops();
			if (!end && ticks != null && ticks[i] < 0)
			{
				continue;
			}
			TripOption.Kind kind = end ? null : o.kind(i);
			int v = end ? -1 : o.target(i);
			boolean conditional = !end && ifNeeded != null && ifNeeded[i];
			boolean plainChange = kind == TripOption.Kind.TOGGLE && !conditional;
			// Close a run of plain changes, or of checks, that this stop does not continue.
			if (runLength > 0 && !(plainChange && v == runVent))
			{
				parts.add(runLength == 1 ? single : "flip " + letter(runVent) + " (x" + runLength + ")");
				runLength = 0;
			}
			if (!checks.isEmpty() && kind != TripOption.Kind.CHECK)
			{
				StringBuilder c = new StringBuilder("check ");
				for (int k = 0; k < checks.size(); k++)
				{
					c.append(k == 0 ? "" : " and ").append(letter(checks.get(k)));
				}
				parts.add(c.toString());
				checks.clear();
			}
			if (end)
			{
				break;
			}
			int bit = 1 << v;
			boolean blocked = (w.chambers & bit) != 0;
			if (kind == TripOption.Kind.CHECK)
			{
				if (!w.known[v])
				{
					checks.add(v);
					w.known[v] = true;
				}
			}
			else if (conditional)
			{
				parts.add(blocked ? "unblock " + letter(v) + " if over " + (50 + ChamberPlan.NEAR_HALF)
					: "block " + letter(v) + " if under " + (50 - ChamberPlan.NEAR_HALF));
				// Made or not by what is seen: the chamber's status after it is not known here.
			}
			else
			{
				int moves = ticks == null ? -1 : Math.max(0, (ticks[i] - w.now) / MineRules.MOVE_PERIOD);
				int vent = moves < 0 ? -1 : drift(w.seen[v], blocked, moves);
				boolean away = vent >= 0 && (blocked ? vent < 50 : vent > 50);
				single = (blocked ? "unblock " : "block ") + letter(v) + (away ? " (for points)" : "");
				runVent = v;
				runLength++;
				w.chambers ^= bit;
			}
		}
		String body = String.join(", ", parts);
		switch (o.anchor)
		{
			case START:
				return "start: " + (parts.isEmpty() ? "walk to the boulder" : body);
			case AFTER:
				return "when stage " + o.stage + " is done: " + (parts.isEmpty() ? "walk on" : body);
			case AT:
				return parts.isEmpty() ? "nothing to do" : body + (parts.size() == 1 ? " and return" : ", return");
			default:
				return describeExit(o);
		}
	}

	/** The way out: "leave", or "leave, checking B and C" for an exit that checks vents for points. */
	static String describeExit(TripOption exit)
	{
		StringBuilder s = new StringBuilder("leave");
		for (int i = 0; i < exit.stops(); i++)
		{
			s.append(i == 0 ? ", checking " : " and ").append(letter(exit.target(i)));
		}
		return s.toString();
	}

	/**
	 * A check plan's decision, as the planner names it, made readable: without where trip times
	 * came from, "rock" or "from stage k", and "after stage k: ... on the way" as "when stage k is
	 * done: ...". (Only in the plan details.)
	 */
	static String tidy(String decision)
	{
		return decision.replaceAll(" \\((?:measured|estimated|from [^)]*)\\)", "")
			.replaceAll("rock, ", "")
			.replaceAll("from stage \\d: ", "")
			.replaceAll("after stage (\\d): ([^;]*?)(?: on the way)?(;|$)", "when stage $1 is done: $2$3");
	}

	private static char letter(int vent)
	{
		return (char) ('A' + vent);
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

	/** A game tick as the time left on the game's own timer (1000 ticks from the start), m:ss. */
	static String clock(int elapsed)
	{
		int seconds = (int) Math.round(Math.max(0, 1000 - elapsed) * 0.6);
		return String.format("%d:%02d left", seconds / 60, seconds % 60);
	}
}
