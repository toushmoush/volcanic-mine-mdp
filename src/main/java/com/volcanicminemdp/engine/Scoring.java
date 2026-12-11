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

/**
 * Scores a plan on the planner's runs: what each run mines, holds and is worth when it leaves
 * (by the plan's leave rule, after a rescue if one fires), and the best leave rule for a plan,
 * held to the death limit. Split out of {@link Planner}, which searches plans and holds the
 * public types.
 */
final class Scoring
{
	private Scoring()
	{
	}

	/** Expected outcomes of one way of leaving, over a set of runs. */
	/** A run after a rescue set off at tick {@code at}: when it falls below the floor and collapses. */
	static final class Rescue
	{
		final int at;
		final int below;
		final int collapse;
		/** Flips the rescue made that still pay. */
		final int flips;
		/** Stability after each of the context's updates. */
		final byte[] stability;

		/** Ticks of mining lost, and the tick of the last fix. */
		final int lost;
		final int fixedBy;

		Rescue(int at, int below, int collapse, int flips, byte[] stability, int lost, int fixedBy)
		{
			this.at = at;
			this.below = below;
			this.collapse = collapse;
			this.flips = flips;
			this.stability = stability;
			this.lost = lost;
			this.fixedBy = fixedBy;
		}
	}

	static final class Eval
	{
		double value;
		double risk;
		double collapse;
		double early;
		/** Among runs leaving early: ticks early, and whether staying would have gone below the floor. */
		double earlyBy;
		double earlyNeeded;
		double rescued;
		double points;
		int leave = Integer.MAX_VALUE;
	}

	/**
	 * A plan's runs and what leaving at each of its decision points would be worth, ready to score
	 * any leave rule against.
	 */
	static final class Scorer
	{
		private final Timeline tl;
		private final Risk.Paths paths;
		private final int[] members;
		private final Ctx c;
		private final double[] cumXp;
		private final double[] cumPoints;
		/** Points from mining alone, for the mining a left-out fix gives back. */
		private final double[] cumMined;
		/** The ticks the rule may leave at, ascending, before the natural leave. */
		private final int[] decide;
		/** {@code projected[trend][k][j]}: the rule's projection at decision k for member j, less the floor. */
		private final float[][][] projected;
		/** Whether runs still in at 5:00 go on into the second half (index of the 5:00 update), or -1. */
		private final int carryAt;
		private final double hitsAtReroll;
		private final int flipsAtReroll;
		/** For rescues: the plan's chambers, each decision's index in {@code c.updates}, and their outcomes. */
		private final ChamberPlan chambers;
		private final int[] decideUpdate;
		private final Rescue[][] rescues;
		/** At each decision: the rescue's timings, and whether there is time for it before the natural leave. */
		private final int[][][] timing;
		private final boolean[] rescuable;

		Scorer(Timeline tl, Risk.Paths paths, int[] members, Ctx c, int earliest)
		{
			this.tl = tl;
			this.paths = paths;
			this.members = members;
			this.c = c;
			int last = tl.leave;
			int u = c.updates.length - 1;
			carryAt = c.second != null && tl.leave > MineRules.REROLL_TICK && u >= 0
				&& c.updates[u] == MineRules.REROLL_TICK ? u : -1;
			hitsAtReroll = SecondHalf.hitsDone(tl.stageAt(MineRules.REROLL_TICK), tl.hitsLeft[Math.min(MineRules.REROLL_TICK, last)]);
			flipsAtReroll = c.progress.flipsUsed + tl.togglesBy(MineRules.REROLL_TICK);
			cumXp = new double[last + 1];
			cumPoints = new double[last + 1];
			cumMined = new double[last + 1];
			for (int t = c.now + 1; t <= last; t++)
			{
				cumXp[t] = cumXp[t - 1] + tl.xp[t];
				cumPoints[t] = cumPoints[t - 1] + tl.points[t] + tl.bonus[t];
				cumMined[t] = cumMined[t - 1] + tl.points[t];
			}

			List<Integer> at = new ArrayList<>();
			for (int i = 0; i < c.updates.length; i++)
			{
				int d = c.updates[i];
				if (d > earliest && d < tl.leave && !tl.inTrip[d] && d + tl.exitAt(d) <= MineRules.GAME_TICKS - 1)
				{
					at.add(i);
				}
			}
			decide = new int[at.size()];
			decideUpdate = new int[at.size()];
			for (int k = 0; k < decide.length; k++)
			{
				decide[k] = c.updates[at.get(k)];
				decideUpdate[k] = at.get(k);
			}
			chambers = tl.chamberPlan(c.progress.chambers);
			rescues = new Rescue[decide.length][];
			timing = new int[decide.length][][];
			rescuable = new boolean[decide.length];
			for (int k = 0; k < decide.length; k++)
			{
				int d = decide[k];
				timing[k] = rescueTiming(tl.stageAt(d), tl.known(1, d) && tl.known(2, d));
				rescuable[k] = d + timing[k][3][0] < tl.leave;
			}
			int n = size();
			projected = new float[TRENDS.length][decide.length][n];
			LeaveRule[] rules = new LeaveRule[TRENDS.length];
			for (int x = 0; x < TRENDS.length; x++)
			{
				rules[x] = new LeaveRule(0, TRENDS[x]);
			}
			int floor = c.s.safetyFloor;
			for (int j = 0; j < n && decide.length > 0; j++)
			{
				int r = run(j);
				int prev = c.stability;
				int change = c.change;
				int k = 0;
				for (int i = 0; i < c.updates.length && k < decide.length; i++)
				{
					int seen = paths.observedStability[i][r];
					int latest = seen - prev;
					// The change before the re-roll says nothing about how the new vents will move.
					boolean firstAfterReroll = c.updates[i] - MineRules.UPDATE_PERIOD == MineRules.REROLL_TICK;
					int moved = firstAfterReroll ? 0 : latest - change;
					prev = seen;
					change = latest;
					if (at.get(k) == i)
					{
						int d = decide[k];
						int out = Math.min(d + MineRules.UPDATE_PERIOD + tl.exitAt(d), c.horizon);
						int ahead = Math.max(0, (Math.min(out, MineRules.LAST_UPDATE_TICK) - d) / MineRules.UPDATE_PERIOD);
						for (int x = 0; x < TRENDS.length; x++)
						{
							projected[x][k][j] = (float) (rules[x].project(seen, latest, moved, ahead) - floor);
						}
						k++;
					}
				}
			}
		}

		int size()
		{
			return members == null ? paths.size() : members.length;
		}

		int run(int j)
		{
			return members == null ? j : members[j];
		}

		/** Outcomes when every run leaves at {@code leave}. */
		Eval fixed(int leave)
		{
			Eval e = new Eval();
			double mass = 0;
			for (int j = 0; j < size(); j++)
			{
				int r = run(j);
				double w = paths.weight(r);
				mass += w;
				add(e, r, w, leave, null);
			}
			return finish(e, mass);
		}

		/** Outcomes under a leave rule (trend index {@code x}), with or without a rescue first. */
		Eval rule(double margin, int x)
		{
			return rule(margin, x, Double.NEGATIVE_INFINITY);
		}

		Eval rule(double margin, int x, double rescueMargin)
		{
			Eval e = new Eval();
			double mass = 0;
			int floor = c.s.safetyFloor;
			for (int j = 0; j < size(); j++)
			{
				int r = run(j);
				double w = paths.weight(r);
				mass += w;
				int leave = tl.leave;
				Rescue saved = null;
				int k = 0;
				for (; k < decide.length; k++)
				{
					if (projected[x][k][j] < margin)
					{
						leave = decide[k];
						break;
					}
					if (projected[x][k][j] < rescueMargin && rescuable[k])
					{
						saved = rescue(k, j);
						break;
					}
				}
				if (saved != null)
				{
					// The same rule on the rescued run, at every update from then on: the trip passes
					// the stairs, so the player can give up on it and leave.
					e.rescued += w;
					int prev = c.stability;
					int change = c.change;
					int next = k + 1;
					for (int i = 0; i < c.updates.length && next < decide.length; i++)
					{
						int seen = saved.stability[i];
						int latest = seen - prev;
						boolean firstAfterReroll = c.updates[i] - MineRules.UPDATE_PERIOD == MineRules.REROLL_TICK;
						int moved = firstAfterReroll ? 0 : latest - change;
						prev = seen;
						change = latest;
						if (decideUpdate[next] != i)
						{
							continue;
						}
						int d = decide[next++];
						if (projection(x, d, seen, latest, moved) - floor < margin)
						{
							leave = d;
							break;
						}
					}
				}
				if (leave < tl.leave)
				{
					e.early += w;
					e.earlyBy += w * (tl.leave - leave);
					int stayedOut = Math.min(tl.leave + tl.exitAt(tl.leave), c.horizon);
					e.earlyNeeded += (saved != null ? saved.below : paths.below[r]) <= stayedOut ? w : 0;
				}
				add(e, r, w, leave, saved);
			}
			return finish(e, mass);
		}

		private double projection(int x, int d, int seen, int latest, int moved)
		{
			int out = Math.min(d + MineRules.UPDATE_PERIOD + tl.exitAt(d), c.horizon);
			int ahead = Math.max(0, (Math.min(out, MineRules.LAST_UPDATE_TICK) - d) / MineRules.UPDATE_PERIOD);
			return new LeaveRule(0, TRENDS[x]).project(seen, latest, moved, ahead);
		}

		/** Run j rescued at decision k, computed once. */
		private Rescue rescue(int k, int j)
		{
			if (rescues[k] == null)
			{
				rescues[k] = new Rescue[size()];
			}
			Rescue res = rescues[k][j];
			if (res == null)
			{
				byte[] st = new byte[c.updates.length];
				int[] o = Risk.rescue(c.runs, run(j), chambers, decide[k], timing[k], c.horizon, c.s.safetyFloor, c.updates, st);
				int flipsLeft = Math.max(0, Rewards.MAX_FLIPS - c.progress.flipsUsed - tl.togglesBy(Math.min(o[4], tl.leave)));
				int flips = Math.min(Integer.bitCount(o[2]), flipsLeft);
				res = new Rescue(decide[k], o[0], o[1], flips, st, o[3], o[4]);
				rescues[k][j] = res;
			}
			return res;
		}

		/** The tick whose mining has been done by {@code t}, after a rescue's lost ticks. */
		private static int mined(int t, Rescue saved)
		{
			return saved == null || t <= saved.at ? t : Math.max(saved.at, t - saved.lost);
		}

		private void add(Eval e, int r, double w, int leave, Rescue saved)
		{
			if (carryAt >= 0 && leave == tl.leave)
			{
				carry(e, r, w, saved);
				return;
			}
			int out = Math.min(leave + tl.exitAt(leave), c.horizon);
			int collapsedAt = saved != null ? saved.collapse : paths.collapse[r];
			int belowAt = saved != null ? saved.below : paths.below[r];
			boolean dead = belowAt <= out;
			boolean gone = collapsedAt <= out;
			int minedTo = Math.max(c.now, mined(Math.min(leave, collapsedAt), saved));
			double xp = cumXp[minedTo] + back(cumXp, r, minedTo);
			boolean fixed = saved != null && leave >= saved.fixedBy;
			double points = c.progress.points + cumPoints[mined(leave, saved)] + tl.exitBonus
				+ (fixed ? Rewards.FLIP_POINTS * saved.flips : 0) - Rewards.FLIP_POINTS * unneeded(r, leave)
				+ back(cumMined, r, mined(leave, saved));
			double rate = Rewards.XP_PER_POINT * c.m.xpMultiplier;
			// Time saved counts to the real exit, not one capped at the horizon: past the last update
			// a sooner finish still starts the next game sooner (game 11). A collapse saves nothing
			// (as for runs carried past 5:00): crediting the time a death "saved" favoured risk.
			e.value += w * (xp + (gone ? 0 : rate * points + timeSaved(leave + tl.exitAt(leave))));
			e.points += w * points;
			e.risk += dead ? w : 0;
			e.collapse += gone ? w : 0;
			e.leave = Math.min(e.leave, leave);
		}

		/**
		 * Out (or dead) at {@code out}: the next game starts that much before the end of this one,
		 * and those ticks are worth the cycle's XP rate. (Counted to 0:30 at first, which made a
		 * finish after it worth nothing over one at the last moment.)
		 */
		private double timeSaved(int out)
		{
			return c.s.xpPerTickSaved * Math.max(0, MineRules.GAME_TICKS - out);
		}

		/** Flips the plan counted on that run {@code r} did not make by {@code t}: fixes it did not need. */
		private int unneeded(int r, int t)
		{
			return paths.skipped == null ? 0 : Math.min(Integer.bitCount(paths.skipped[r]), tl.paidFixesIfNeededBy(t));
		}

		/**
		 * The mining run {@code r} gets back by tick {@code t} from fixes it left out: everything after
		 * them happens that much sooner, so by {@code t} it has mined about what the plan mines in its
		 * last ticks before {@code t} once more.
		 */
		private double back(double[] cum, int r, int t)
		{
			if (paths.skipped == null || paths.skipped[r] == 0)
			{
				return 0;
			}
			int g = tl.savedBy(paths.skipped[r], t);
			return g == 0 ? 0 : cum[t] - cum[Math.max(c.now, t - g)];
		}

		/**
		 * A run still in at 5:00: the first half as planned, then the second half's value from the
		 * table (time saved included, as the table's plans are scored the same way).
		 */
		private void carry(Eval e, int r, double w, Rescue saved)
		{
			int t = MineRules.REROLL_TICK;
			int collapsedAt = saved != null ? saved.collapse : paths.collapse[r];
			int belowAt = saved != null ? saved.below : paths.below[r];
			boolean dead = belowAt <= t;
			boolean gone = collapsedAt <= t;
			int done = mined(t, saved);
			int minedTo = Math.max(c.now, mined(Math.min(t, collapsedAt), saved));
			double xp = cumXp[minedTo] + back(cumXp, r, minedTo);
			double held = c.progress.points + cumPoints[done] + (saved != null ? Rewards.FLIP_POINTS * saved.flips : 0)
				- Rewards.FLIP_POINTS * unneeded(r, t) + back(cumMined, r, done);
			double rate = Rewards.XP_PER_POINT * c.m.xpMultiplier;
			int seen = saved != null ? saved.stability[carryAt] : paths.observedStability[carryAt][r];
			double hits = saved != null ? SecondHalf.hitsDone(tl.stageAt(done), tl.hitsLeft[done]) : hitsAtReroll;
			int flips = flipsAtReroll + (saved != null ? saved.flips : 0) - unneeded(r, t);
			double[] after = gone ? new double[2] : c.second.at(seen, hits, flips);
			e.value += w * (xp + (gone ? 0 : rate * held + after[0]));
			e.points += w * (held + after[1]);
			e.risk += dead ? w : 0;
			e.collapse += gone ? w : 0;
			e.leave = Math.min(e.leave, tl.leave);
		}

		private static Eval finish(Eval e, double mass)
		{
			if (mass > 0)
			{
				e.value /= mass;
				e.points /= mass;
				e.risk /= mass;
				e.collapse /= mass;
				e.rescued /= mass;
				if (e.early > 0)
				{
					e.earlyBy /= e.early;
					e.earlyNeeded /= e.early;
				}
				e.early /= mass;
			}
			return e;
		}

		/** The boldest rule within the risk limit, and its outcomes; the least risky one if none is. */
		/** As below, searching rescues too if {@code rescue}. */
		Object[] best(boolean rescue)
		{
			double max = c.s.maxRisk;
			Eval never = rule(Double.NEGATIVE_INFINITY, 0);
			if (never.risk <= max || decide.length == 0)
			{
				return new Object[]{LeaveRule.NEVER, never};
			}
			Eval best = null;
			LeaveRule bestRule = null;
			Eval safest = null;
			LeaveRule safestRule = null;
			for (int y = 0; y < TRENDS.length * (1 + (rescue ? RESCUE_ABOVE.length : 0)); y++)
			{
				int x = y % TRENDS.length;
				int z = y / TRENDS.length - 1;
				double above = z < 0 ? Double.NEGATIVE_INFINITY : RESCUE_ABOVE[z];
				Eval high = rule(MARGIN_HIGH, x, MARGIN_HIGH + above);
				if (safest == null || high.risk < safest.risk)
				{
					safest = high;
					safestRule = new LeaveRule(MARGIN_HIGH, TRENDS[x], MARGIN_HIGH + above);
				}
				if (high.risk > max)
				{
					continue;
				}
				double lo = MARGIN_LOW;
				double hi = MARGIN_HIGH;
				Eval atHi = high;
				Eval atLo = rule(lo, x, lo + above);
				if (atLo.risk <= max)
				{
					hi = lo;
					atHi = atLo;
				}
				else
				{
					for (int i = 0; i < MARGIN_STEPS; i++)
					{
						double mid = (lo + hi) / 2;
						Eval e = rule(mid, x, mid + above);
						if (e.risk <= max)
						{
							hi = mid;
							atHi = e;
						}
						else
						{
							lo = mid;
						}
					}
				}
				if (best == null || atHi.value > best.value)
				{
					best = atHi;
					bestRule = new LeaveRule(hi, TRENDS[x], hi + above);
				}
			}
			return best != null ? new Object[]{bestRule, best} : new Object[]{safestRule, safest};
		}

		/** Where in {@code TRENDS} a rule's trend is. */
		static int trendIndex(LeaveRule rule)
		{
			for (int x = 0; x < TRENDS.length; x++)
			{
				if (TRENDS[x] == rule.trend)
				{
					return x;
				}
			}
			throw new IllegalArgumentException("trend " + rule.trend + " is not one the planner uses");
		}
	}

	/** A plan at its natural timeline with its boldest safe leave rule; null if it cannot be made. */
	static Option scorePlan(Plan p, Ctx c)
	{
		return scorePlan(p, c, false);
	}

	/** As above; {@code rescue}: its leave rule may check and fix before leaving. */
	static Option scorePlan(Plan p, Ctx c, boolean rescue)
	{
		Timeline tl = Timeline.natural(c.progress, c.m, p, c.now, c.checked, c.s.xpPerTickSaved);
		if (!tl.valid || tl.lastStop > c.horizon || tl.blindChange(c.sure))
		{
			return null;
		}
		return closed(p, tl, c.atUpdates(tl), null, c, c.now, rescue);
	}

	/**
	 * Scores a plan over {@code members} of the runs (all if null), choosing its leave rule; the
	 * rule may leave only at updates after {@code earliest}.
	 */
	static Option closed(Plan p, Timeline tl, Risk.Paths paths, int[] members, Ctx c, int earliest)
	{
		return closed(p, tl, paths, members, c, earliest, false);
	}

	static Option closed(Plan p, Timeline tl, Risk.Paths paths, int[] members, Ctx c, int earliest, boolean rescue)
	{
		Object[] b = new Scorer(tl, paths, members, c, earliest).best(rescue);
		Eval e = (Eval) b[1];
		return new Option(p, e, e.risk <= c.s.maxRisk, (LeaveRule) b[0]);
	}

	/** Scores a plan under a given leave rule, as chosen elsewhere: to test a choice on fresh runs. */
	static Option underRule(Plan p, Timeline tl, Risk.Paths paths, int[] members, Ctx c, int earliest, LeaveRule rule)
	{
		Scorer sc = new Scorer(tl, paths, members, c, earliest);
		Eval e = rule == LeaveRule.NEVER ? sc.rule(Double.NEGATIVE_INFINITY, 0)
			: sc.rule(rule.margin, Scorer.trendIndex(rule), rule.rescueMargin);
		return new Option(p, e, e.risk <= c.s.maxRisk, rule);
	}

	/** Walking out at {@code leave}; null if that cannot be done. */
	static Option leaveAt(Plan p, Ctx c, int leave)
	{
		Timeline tl = new Timeline(c.progress, c.m, p, c.now, leave, c.checked);
		if (!tl.valid)
		{
			return null;
		}
		Eval e = new Scorer(tl, c.atUpdates(tl), null, c, Integer.MAX_VALUE).fixed(leave);
		return new Option(p, e, e.risk <= c.s.maxRisk, LeaveRule.NEVER);
	}

	/** Safe beats unsafe; then more value if safe, less risk if not. */
	static boolean better(Option a, Option b)
	{
		if (b == null)
		{
			return true;
		}
		if (a.safe != b.safe)
		{
			return a.safe;
		}
		if (a.safe)
		{
			return a.value > b.value;
		}
		return a.risk < b.risk || a.risk == b.risk && a.value > b.value;
	}
}
