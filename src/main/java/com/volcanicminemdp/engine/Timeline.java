package com.volcanicminemdp.engine;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * What a plan does tick by tick: expected points and XP from mining, when each chamber toggles,
 * which vents get checked, and when the player leaves. Mining is modelled as a fluid: each tick at
 * the boulder removes 1/ticksPerHit of a hit and earns that share of the stage's expected points.
 *
 * <p>A trip mid-stage pushes all later mining back by its length, so what it costs is the mining
 * at the end of the game, whenever the trip is made. A trip during a stage change costs only its
 * extra over the direct walk. If the boulder would be finished with time to spare, trips cost
 * nothing at all.
 */
final class Timeline
{
	/** Expected points from mining on each tick (the completion bonus included). */
	final double[] points = new double[MineRules.GAME_TICKS + 1];
	final double[] xp = new double[MineRules.GAME_TICKS + 1];
	/** Flip and check points earned on each tick by trips' stops (not the exit's). */
	final double[] bonus = new double[MineRules.GAME_TICKS + 1];
	/** Whether the player is away on a trip on each tick, so cannot simply walk out from the boulder. */
	final boolean[] inTrip = new boolean[MineRules.GAME_TICKS + 1];
	/** Hits left in the stage being mined at the end of each tick. */
	final double[] hitsLeft = new double[MineRules.GAME_TICKS + 1];
	/** {tick, chamber} for each toggle, in tick order. */
	final List<int[]> toggles = new ArrayList<>();
	/** Every stop of the plan's trips and its exit: see {@link #schedule(List, Plan.Choice, int, int)}. */
	private final List<int[]> stops = new ArrayList<>();
	private final Plan plan;
	/** {tick, vent} for each check, in tick order. */
	final List<int[]> checks = new ArrayList<>();
	/** The last tick of mining: the player starts leaving after it. */
	final int leave;
	/** Flip and check points the plan earns, the exit's included. */
	final int bonusPoints;
	/** Check points the exit earns (stops on the way out). */
	final int exitBonus;
	/** False if the plan cannot be carried out as given (a trip at the wrong stage, a stop after leaving). */
	final boolean valid;
	/** The last tick of any trip's stop before leaving, or -1. */
	final int lastStop;
	/** The tick each stage (1-5) is finished, or -1 if not before leaving. */
	final int[] stageDone = new int[Rewards.STAGES + 1];
	/** The stage being mined or walked to on each tick from the start to leaving: where the exit starts. */
	private final int[] stageAt = new int[MineRules.GAME_TICKS + 1];
	private final int from;
	private final PlayerModel m;
	private final TripOption exit;

	/**
	 * The plan, leaving once the boulder is done, or else as late as it can and still be out by
	 * the end: at the last tick of play unless the walk out from where the player is then would
	 * take too long. (Leaving at the last tick whatever happened made every trip free in a game
	 * the boulder would be done early, so a 57-tick trip to C tied with flipping B beside the
	 * player: game 11.)
	 */
	static Timeline natural(Progress progress, PlayerModel m, Plan plan, int from, boolean[] checkedNow, double perTick)
	{
		Timeline full = new Timeline(progress, m, plan, from, Math.max(from, Rewards.LAST_ACTION_TICK), checkedNow);
		int latest = full.leave;
		for (int t = from; t <= full.leave; t++)
		{
			if (full.stageAt[t] > Rewards.STAGES)
			{
				latest = t;
				break;
			}
		}
		Timeline last = null;
		for (int t = latest; t > from && last == null; t--)
		{
			if (t + full.exitAt(t) <= MineRules.GAME_TICKS - 1)
			{
				last = t == full.leave ? full : new Timeline(progress, m, plan, from, t, checkedNow);
			}
		}
		if (last == null)
		{
			return new Timeline(progress, m, plan, from, from, checkedNow);
		}
		// Or out from the stage just finished, not walking on to the next for a few hits and its
		// longer way out (game 2 at 850: staying walked to stage 5 at the end, 53 ticks out against
		// 31 from stage 4, so a pointless flip that delayed the walk looked 20 ticks quicker).
		int d = -1;
		for (int k = 1; k <= Rewards.STAGES; k++)
		{
			if (full.stageDone[k] > from && full.stageDone[k] < last.leave)
			{
				d = Math.max(d, full.stageDone[k]);
			}
		}
		if (d < 0)
		{
			return last;
		}
		Timeline early = new Timeline(progress, m, plan, from, d, checkedNow);
		return early.valid && early.worth(m, perTick) > last.worth(m, perTick) ? early : last;
	}

	/**
	 * The last tick the player can stop mining and still be out by the end, the exit's margin
	 * included, from wherever the plan has them then ({@code from} if no tick is late enough).
	 * Unlike {@link #natural}'s leave, never earlier because the boulder is done.
	 */
	static int deadline(Progress progress, PlayerModel m, Plan plan, int from, boolean[] checkedNow)
	{
		Timeline full = new Timeline(progress, m, plan, from, Math.max(from, Rewards.LAST_ACTION_TICK), checkedNow);
		for (int t = full.leave; t > from; t--)
		{
			if (t + full.exitAt(t) <= MineRules.GAME_TICKS - 1)
			{
				return t;
			}
		}
		return from;
	}

	/** What mining from the start of this timeline to leaving, then going out, is worth in XP. */
	private double worth(PlayerModel m, double perTick)
	{
		double w = perTick * (MineRules.GAME_TICKS - leave - exitAt(leave));
		for (int t = from + 1; t <= leave; t++)
		{
			w += xp[t] + Rewards.XP_PER_POINT * m.xpMultiplier * points[t];
		}
		return w;
	}

	/** The tick each of the plan's trips sets off, if it does. */
	private final java.util.Map<Plan.Choice, Integer> departs = new java.util.IdentityHashMap<>();

	/**
	 * The plan's trips in the order they are made, as the plan is timed now, each with when its
	 * stops are made and which changes are made only if needed (as the planner scores them);
	 * trips it would not make come last.
	 */
	static List<Plan.Step> steps(Progress progress, PlayerModel m, Plan plan, int from, boolean[] checkedNow, double perTick)
	{
		Timeline tl = natural(progress, m, plan, from, checkedNow, perTick);
		List<Plan.Step> out = new ArrayList<>();
		for (int k = 0; k < plan.choices().size(); k++)
		{
			Plan.Choice c = plan.choices().get(k);
			int[] ticks = new int[c.option.stops()];
			boolean[] ifNeeded = new boolean[c.option.stops()];
			Arrays.fill(ticks, -1);
			for (int[] s : tl.stops)
			{
				if (s[5] == k)
				{
					ticks[s[6]] = s[0];
				}
			}
			for (int[] t : tl.toggles)
			{
				if (t[5] == k)
				{
					ifNeeded[t[6]] = t[2] != 0;
				}
			}
			out.add(new Plan.Step(c, tl.departs.getOrDefault(c, Integer.MAX_VALUE), ticks, ifNeeded));
		}
		out.sort(java.util.Comparator.comparingInt(st -> st.departs));
		return out;
	}

	private int indexOf(Plan.Choice c)
	{
		List<Plan.Choice> all = plan.choices();
		for (int k = 0; k < all.size(); k++)
		{
			if (all.get(k) == c)
			{
				return k;
			}
		}
		throw new IllegalArgumentException("not in the plan: " + c);
	}

	/** The stage being mined or walked to on tick {@code t} (from the start to leaving). */
	int stageAt(int t)
	{
		return stageAt[Math.max(from, Math.min(t, leave))];
	}

	/** Chamber toggles made by the end of tick {@code t}. */
	int togglesBy(int t)
	{
		int n = 0;
		for (int[] x : toggles)
		{
			n += x[0] <= t ? 1 : 0;
		}
		return n;
	}

	/** Ticks to get out from the boulder of the stage on tick {@code t} (at most the leave tick). */
	int exitAt(int t)
	{
		return ceil(m.exitTicks(exit, stageAt[Math.max(from, Math.min(t, leave))]));
	}

	/** Whether {@code vent} has been checked by tick {@code t} in t's half, before or by the plan. */
	boolean known(int vent, int t)
	{
		int half = t >= MineRules.REROLL_TICK ? MineRules.REROLL_TICK : 0;
		if (from >= half && checkedNow[vent])
		{
			return true;
		}
		for (int[] c : checks)
		{
			if (c[1] == vent && c[0] >= half && c[0] <= t)
			{
				return true;
			}
		}
		return false;
	}

	private final boolean[] checkedNow;

	/**
	 * Whether the plan changes a chamber whose vent the player cannot judge: not checked this half
	 * by then, and not one the filter is sure about ({@code sure}). Flips that cancel out at once
	 * (block, then unblock within {@link #BLIND_PAIR} ticks, as for flip points) leave the chamber
	 * as it was and are fine; anything else is a blind change.
	 */
	boolean blindChange(boolean[] sure)
	{
		for (int v = 0; v < 3; v++)
		{
			if (sure[v])
			{
				continue;
			}
			List<Integer> blind = new ArrayList<>();
			for (int[] t : toggles)
			{
				if (t[1] == v && !known(v, t[0]))
				{
					blind.add(t[0]);
				}
			}
			blind.sort(null);
			if (blind.size() % 2 != 0)
			{
				return true;
			}
			for (int i = 0; i < blind.size(); i += 2)
			{
				if (blind.get(i + 1) - blind.get(i) > BLIND_PAIR)
				{
					return true;
				}
			}
		}
		return false;
	}

	/** At most this long between a blind flip and the one that undoes it: one vent move. */
	static final int BLIND_PAIR = MineRules.MOVE_PERIOD;

	Timeline(Progress progress, PlayerModel m, Plan plan, int from, int leave, boolean[] checkedNow)
	{
		this.checkedNow = checkedNow.clone();
		this.leave = leave;
		this.from = from;
		this.m = m;
		this.exit = plan.exit();
		this.plan = plan;
		boolean ok = leave >= from;

		int stage = progress.stage;
		double hits = progress.hitsLeft;
		int busy = progress.floatTicks;
		int tripBusy = 0;
		Plan.Choice start = plan.find(TripOption.Anchor.START, 0);
		if (start != null)
		{
			// Timed from the game start: from a later tick, the player is partway along it, its
			// stops so far are behind them (and seen), and mining starts when it ends. At the start
			// this is the trip's extra over walking straight to the boulder.
			int until = ceil(start.option.total) - Math.max(from, ceil(start.option.direct));
			ok &= from == 0 || until > 0;
			busy += Math.max(0, until);
			tripBusy = Math.max(0, until);
			schedule(stops, start, 0, from);
		}
		List<Plan.Choice> at = new ArrayList<>();
		for (Plan.Choice c : plan.choices())
		{
			if (c.option.anchor == TripOption.Anchor.AT)
			{
				at.add(c);
			}
			else if (c.option.anchor == TripOption.Anchor.AFTER && c.option.stage < stage)
			{
				ok = false;
			}
		}
		at.sort(Comparator.comparingInt(c -> c.start));
		int nextAt = 0;
		int[] afterDone = new int[Rewards.STAGES + 1];
		Arrays.fill(afterDone, -1);
		Arrays.fill(stageDone, -1);

		double rate = 1 / m.ticksPerHit;
		stageAt[from] = stage;
		hitsLeft[from] = hits;
		for (int t = from + 1; t <= leave; t++)
		{
			stageAt[t] = stage;
			hitsLeft[t] = hits;
			if (nextAt < at.size() && at.get(nextAt).start == t)
			{
				Plan.Choice c = at.get(nextAt++);
				ok &= busy == 0 && stage == c.option.stage;
				busy += ceil(c.option.total);
				tripBusy = Math.max(tripBusy, ceil(c.option.total));
				schedule(stops, c, t);
			}
			inTrip[t] = tripBusy > 0;
			if (tripBusy > 0)
			{
				tripBusy--;
			}
			if (busy > 0)
			{
				busy--;
				continue;
			}
			if (stage > Rewards.STAGES)
			{
				continue;
			}
			double h = Math.min(rate, hits);
			points[t] += h * m.pointsPerHit(stage);
			xp[t] += h * m.xpPerHit(stage);
			hits -= h;
			hitsLeft[t] = hits;
			if (hits <= 1e-9)
			{
				int done = stage++;
				stageDone[done] = t;
				if (done == Rewards.STAGES)
				{
					points[t] += Rewards.COMPLETION_POINTS;
					continue;
				}
				hits = Rewards.STAGE_HITS[stage - 1];
				busy = m.transitionTicks;
				Plan.Choice after = plan.find(TripOption.Anchor.AFTER, done);
				if (after != null)
				{
					busy += ceil(after.option.extra());
					tripBusy = busy;
					schedule(stops, after, t);
					afterDone[done] = t;
				}
			}
		}
		// Every trip must have happened, and every stop before leaving.
		ok &= nextAt == at.size();
		for (Plan.Choice c : plan.choices())
		{
			if (c.option.anchor == TripOption.Anchor.AFTER)
			{
				ok &= afterDone[c.option.stage] >= 0;
			}
		}
		int last = -1;
		for (int[] s : stops)
		{
			ok &= s[0] <= leave;
			last = Math.max(last, s[0]);
		}
		this.lastStop = last;
		// Leaving later than the last tick of play, or too late to be out by 0:00, is not possible,
		// except leaving right now.
		ok &= leave == from || leave <= Rewards.LAST_ACTION_TICK && leave + exitAt(leave) <= MineRules.GAME_TICKS - 1;
		int exitFrom = stops.size();
		schedule(stops, null, leave + ceil(m.exitShift(plan.exit(), stageAt[leave])));
		for (int i = exitFrom; i < stops.size(); i++)
		{
			stops.get(i)[3] = 1;
		}

		stops.sort(Comparator.comparingInt(s -> s[0]));
		boolean[] checked = checkedNow.clone();
		boolean rerolled = from >= MineRules.REROLL_TICK;
		int flipsLeft = Math.max(0, Rewards.MAX_FLIPS - progress.flipsUsed);
		int total = 0;
		int fromExit = 0;
		for (int[] s : stops)
		{
			if (!rerolled && s[0] >= MineRules.REROLL_TICK)
			{
				rerolled = true;
				Arrays.fill(checked, false);
			}
			int earned = 0;
			if (s[1] == TripOption.Kind.TOGGLE.ordinal())
			{
				toggles.add(new int[]{s[0], s[2], 0, flipsLeft > 0 ? 1 : 0, s[4], s[5], s[6]});
				if (flipsLeft > 0)
				{
					flipsLeft--;
					earned = Rewards.FLIP_POINTS;
				}
			}
			else
			{
				checks.add(new int[]{s[0], s[2]});
				if (!checked[s[2]])
				{
					checked[s[2]] = true;
					earned = Rewards.CHECK_POINTS;
				}
			}
			total += earned;
			if (s[3] == 1)
			{
				fromExit += earned;
			}
			else if (s[0] <= MineRules.GAME_TICKS)
			{
				bonus[s[0]] += earned;
			}
		}
		this.bonusPoints = total;
		this.exitBonus = fromExit;
		markFixesIfNeeded();
		this.valid = ok;
	}

	private void schedule(List<int[]> stops, Plan.Choice c, int leftAt)
	{
		schedule(stops, c, leftAt, Integer.MIN_VALUE);
	}

	/**
	 * As above, leaving out stops at or before {@code past}: already made. Each stop is {tick,
	 * kind, target, exit mark, ticks saved if it is a fix left out, the trip's index in the plan
	 * (-1 for the exit), the stop's index in the trip}.
	 */
	private void schedule(List<int[]> stops, Plan.Choice c, int leftAt, int past)
	{
		TripOption o = c == null ? plan.exit() : c.option;
		int source = c == null ? -1 : indexOf(c);
		if (c != null)
		{
			departs.put(c, leftAt);
		}
		for (int i = 0; i < o.stops(); i++)
		{
			int t = leftAt + ceil(o.offsets[i]);
			if (t > past)
			{
				int saving = o.kinds[i] == TripOption.Kind.TOGGLE ? (int) Math.round(m.fixSaving(o, i)) : 0;
				stops.add(new int[]{t, o.kinds[i].ordinal(), o.targets[i], 0, saving, source, i});
			}
		}
	}

	static int ceil(double ticks)
	{
		return (int) Math.ceil(ticks - 1e-9);
	}

	/**
	 * The chamber status over time; toggles sharing a tick become one change. A chamber's last
	 * change in a half, after the plan itself has checked that vent (unknown when it was made), is
	 * a fix made only if needed: the player has just seen which way it should go. Changes before it
	 * (flips for points) are made either way.
	 */
	ChamberPlan chamberPlan(int chambers)
	{
		ChamberPlan p = ChamberPlan.constant(chambers);
		int c = chambers;
		for (int i = 0; i < toggles.size(); i++)
		{
			int tick = toggles.get(i)[0];
			c ^= 1 << toggles.get(i)[1];
			if (i + 1 == toggles.size() || toggles.get(i + 1)[0] != tick)
			{
				p = p.then(tick, c);
			}
		}
		for (int[] t : toggles)
		{
			if (t[2] != 0)
			{
				p = p.ifNeeded(t[0], 1 << t[1]);
			}
		}
		return p;
	}

	/**
	 * The ticks run {@code skipped} (a mask over the fixes made only if needed, in order) saves by
	 * {@code t} on the fixes it left out.
	 */
	int savedBy(int skipped, int t)
	{
		int saved = 0;
		int k = 0;
		for (int[] x : toggles)
		{
			if (x[2] != 0)
			{
				saved += (skipped >>> k & 1) != 0 && x[0] <= t ? x[4] : 0;
				k++;
			}
		}
		return saved;
	}

	/** Fixes made only if needed by the end of tick {@code t} that would earn flip points. */
	int paidFixesIfNeededBy(int t)
	{
		int n = 0;
		for (int[] x : toggles)
		{
			n += x[2] != 0 && x[3] != 0 && x[0] <= t ? 1 : 0;
		}
		return n;
	}

	/** Marks each toggle that is a fix made only if needed (see {@link #chamberPlan}). */
	private void markFixesIfNeeded()
	{
		for (int i = 0; i < toggles.size(); i++)
		{
			int[] t = toggles.get(i);
			int v = t[1];
			int half = t[0] >= MineRules.REROLL_TICK ? MineRules.REROLL_TICK : 0;
			boolean knownBefore = from >= half && checkedNow[v];
			boolean seenByPlan = false;
			for (int[] c : checks)
			{
				seenByPlan |= c[1] == v && c[0] >= half && c[0] <= t[0];
			}
			boolean last = true;
			for (int j = i + 1; j < toggles.size(); j++)
			{
				int[] u = toggles.get(j);
				last &= !(u[1] == v && (u[0] >= MineRules.REROLL_TICK) == (t[0] >= MineRules.REROLL_TICK));
			}
			t[2] = !knownBefore && seenByPlan && last ? 1 : 0;
		}
	}

}
