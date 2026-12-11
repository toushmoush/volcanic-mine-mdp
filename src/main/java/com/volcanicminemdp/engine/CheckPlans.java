package com.volcanicminemdp.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

import static com.volcanicminemdp.engine.Planner.*;

import static com.volcanicminemdp.engine.Scoring.*;

/**
 * Check plans: a trip that checks a vent, then one decision per reading (see
 * {@link #checkThenDecide}). Split out of {@link Planner}.
 */
final class CheckPlans
{
	private CheckPlans()
	{
	}

	/**
	 * A trip that checks at least one unchecked vent, then the best way on for each thing the
	 * checks could show. Null if the trip checks nothing new this half or cannot be made.
	 */
	static Option checkThenDecide(Plan base, TripOption trip, int start, List<TripOption> exits, Ctx c)
	{
		Plan first;
		try
		{
			first = base.with(trip, start);
		}
		catch (IllegalArgumentException e)
		{
			return null;
		}
		Timeline tl0 = Timeline.natural(c.progress, c.m, first, c.now, c.checked, c.s.xpPerTickSaved);
		if (!tl0.valid || tl0.lastStop > c.horizon || tl0.blindChange(c.sure))
		{
			return null;
		}
		int leftAt;
		switch (trip.anchor)
		{
			case AT:
				leftAt = start;
				break;
			case AFTER:
				leftAt = tl0.stageDone[trip.stage];
				break;
			default:
				leftAt = c.now;
				break;
		}
		// The checks that tell something new: unchecked vents, seen within the risk horizon.
		List<int[]> looks = new ArrayList<>();
		boolean[] seen = new boolean[3];
		for (int i = 0; i < trip.stops(); i++)
		{
			int v = trip.targets[i];
			int tick = leftAt + Timeline.ceil(trip.offsets[i]);
			if (trip.kinds[i] == TripOption.Kind.CHECK && !c.checked[v] && !seen[v] && tick <= c.horizon)
			{
				seen[v] = true;
				looks.add(new int[]{tick, v});
			}
		}
		if (looks.isEmpty())
		{
			return null;
		}
		looks.sort(Comparator.comparingInt(l -> l[0]));
		int[] ticks = new int[looks.size()];
		int[] what = new int[looks.size()];
		for (int i = 0; i < ticks.length; i++)
		{
			ticks[i] = looks.get(i)[0];
			what[i] = looks.get(i)[1];
		}
		int decide = ticks[ticks.length - 1];

		// Group the runs by what the checks show.
		Risk.Paths p0 = c.paths(tl0, ticks);
		Map<String, List<Integer>> groups = new TreeMap<>();
		Map<String, int[]> lowOf = new HashMap<>();
		for (int r = 0; r < p0.size(); r++)
		{
			int[] low = new int[ticks.length];
			for (int i = 0; i < ticks.length; i++)
			{
				low[i] = seenBy(p0, r, i, what[i]);
			}
			String key = Arrays.toString(low);
			groups.computeIfAbsent(key, k -> new ArrayList<>()).add(r);
			lowOf.putIfAbsent(key, low);
		}
		List<int[]> members = new ArrayList<>();
		List<int[]> lows = new ArrayList<>();
		for (Map.Entry<String, List<Integer>> g : groups.entrySet())
		{
			members.add(g.getValue().stream().mapToInt(Integer::intValue).toArray());
			lows.add(lowOf.get(g.getKey()));
		}

		// The ways on: none, or one more trip decided after the check, each with every way out.
		// When the player is back at the boulder after the check trip: a fix decided on what it showed
		// goes from there (a check on a stage change can end well past the usual lookahead).
		int afterTrip;
		switch (trip.anchor)
		{
			case AT:
				afterTrip = start + Timeline.ceil(trip.total);
				break;
			case AFTER:
				afterTrip = tl0.stageDone[trip.stage] + Timeline.ceil(trip.total);
				break;
			default:
				afterTrip = -1;
				break;
		}
		List<Plan> next = new ArrayList<>();
		next.add(first);
		for (TripOption o : c.m.trips)
		{
			if (o.anchor == TripOption.Anchor.AT && o.stage >= c.progress.stage)
			{
				TreeSet<Integer> starts = new TreeSet<>();
				for (int t = decide + 1; t <= Math.max(c.now + c.s.lookahead, decide + 1); t += 2 * c.s.step)
				{
					starts.add(t);
				}
				if (afterTrip >= 0)
				{
					for (int k = 0; k < 3; k++)
					{
						starts.add(Math.max(decide + 1, afterTrip + 1) + 2 * k * c.s.step);
					}
				}
				for (int t : starts)
				{
					addIfPossible(next, first, o, t);
				}
			}
			else if (o.anchor == TripOption.Anchor.AFTER && o.stage >= c.progress.stage
				&& tl0.stageDone[o.stage] >= decide)
			{
				addIfPossible(next, first, o, -1);
			}
		}

		Option[] best = new Option[members.size()];
		for (Plan q : next)
		{
			Timeline tlq = Timeline.natural(c.progress, c.m, q, c.now, c.checked, c.s.xpPerTickSaved);
			if (!tlq.valid || tlq.lastStop > c.horizon)
			{
				continue;
			}
			Risk.Paths pq = c.atUpdates(tlq);
			List<Plan> variants = new ArrayList<>();
			variants.add(q);
			for (TripOption x : exits)
			{
				variants.add(q.leaving(x));
			}
			for (Plan v : variants)
			{
				Timeline tlv = v == q ? tlq : Timeline.natural(c.progress, c.m, v, c.now, c.checked, c.s.xpPerTickSaved);
				if (!tlv.valid || tlv.blindChange(c.sure))
				{
					continue;
				}
				for (int b = 0; b < best.length; b++)
				{
					Option o = closed(v, tlv, pq, members.get(b), c, decide);
					if (better(o, best[b]))
					{
						best[b] = o;
					}
				}
			}
		}

		// Each branch's choice, re-scored with fixes before leaving: after the check the vents it saw
		// are known, so a rescue no longer has to check first. Only the chosen way on is re-scored,
		// so this costs one rescue search a branch (searching every way on took 10-13 s a plan).
		for (int b = 0; b < best.length; b++)
		{
			if (best[b] != null)
			{
				Timeline tlb = Timeline.natural(c.progress, c.m, best[b].plan, c.now, c.checked, c.s.xpPerTickSaved);
				Option o = closed(best[b].plan, tlb, c.atUpdates(tlb), members.get(b), c, decide, true);
				if (better(o, best[b]))
				{
					best[b] = o;
				}
			}
		}

		double total = 0;
		for (int r = 0; r < p0.size(); r++)
		{
			total += p0.weight(r);
		}
		Plan.Choice check = first.choices().get(0);
		List<Branch> branches = new ArrayList<>();
		double value = 0;
		double collapse = 0;
		double points = 0;
		double early = 0;
		int leave = Integer.MAX_VALUE;
		for (int b = 0; b < best.length; b++)
		{
			if (best[b] == null)
			{
				return null; // no way on at all in this branch
			}
			double w = 0;
			for (int r : members.get(b))
			{
				w += p0.weight(r);
			}
			double pb = w / total;
			Option o = best[b];
			branches.add(new Branch(what, lows.get(b), pb, o, check));
			value += pb * o.value;
			collapse += pb * o.collapse;
			points += pb * o.points;
			early += pb * o.early;
			leave = Math.min(leave, o.leave);
		}
		// Held to the limit on leaving straight after the check; what follows is re-planned then.
		int out = Math.min(decide + tl0.exitAt(decide), c.horizon);
		double prefixRisk = 0;
		for (int r = 0; r < p0.size(); r++)
		{
			prefixRisk += p0.below[r] <= out ? p0.weight(r) : 0;
		}
		prefixRisk /= total;
		return new Option(first, value, prefixRisk, collapse, leave, early, points, prefixRisk <= c.s.maxRisk,
			LeaveRule.NEVER, Collections.unmodifiableList(branches), decide, what, ticks);
	}

	/** The bin a check of vent {@code what} (observation {@code i}) of run {@code r} falls in: its lowest value. */
	static int seenBy(Risk.Paths p, int r, int i, int what)
	{
		return vent(p.observed[i][r], what) / CHECK_BIN * CHECK_BIN;
	}

	static int vent(int packed, int v)
	{
		return v == 0 ? Simulator.ventA(packed) : v == 1 ? Simulator.ventB(packed) : Simulator.ventC(packed);
	}
}
