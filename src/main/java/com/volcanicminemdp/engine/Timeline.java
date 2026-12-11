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
	final double[] points = new double[MineRules.GAME_TICKS + 1];
	final double[] xp = new double[MineRules.GAME_TICKS + 1];
	/** {tick, chamber} for each toggle, in tick order. */
	final List<int[]> toggles = new ArrayList<>();
	/** {tick, vent} for each check, in tick order. */
	final List<int[]> checks = new ArrayList<>();
	/** The last tick of mining: the player starts leaving after it. */
	final int leave;
	/** Flip and check points the plan earns. */
	final int bonusPoints;
	/** False if the plan cannot be carried out as given (a trip at the wrong stage, a stop after leaving). */
	final boolean valid;
	/** The last tick of any trip's stop before leaving, or -1. */
	final int lastStop;

	/** The latest the player can stop mining and still be out by the end with {@code exit}. */
	static int naturalLeave(TripOption exit)
	{
		return Math.min(Rewards.LAST_ACTION_TICK, MineRules.GAME_TICKS - 1 - ceil(exit.total));
	}

	Timeline(Progress progress, PlayerModel m, Plan plan, int from, int leave, boolean[] checkedNow)
	{
		this.leave = leave;
		// Leaving later than the natural time means being inside at 0:00, unless leaving right now.
		boolean ok = leave >= from && (leave <= naturalLeave(plan.exit()) || leave == from);
		List<int[]> stops = new ArrayList<>(); // {tick, kind, target}

		int stage = progress.stage;
		double hits = progress.hitsLeft;
		int busy = progress.floatTicks;
		Plan.Choice start = plan.find(TripOption.Anchor.START, 0);
		if (start != null)
		{
			ok &= from == 0;
			busy += ceil(start.option.extra());
			schedule(stops, start.option, from);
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

		double rate = 1 / m.ticksPerHit;
		for (int t = from + 1; t <= leave; t++)
		{
			if (nextAt < at.size() && at.get(nextAt).start == t)
			{
				Plan.Choice c = at.get(nextAt++);
				ok &= busy == 0 && stage == c.option.stage;
				busy += ceil(c.option.total);
				schedule(stops, c.option, t);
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
			if (hits <= 1e-9)
			{
				int done = stage++;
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
					schedule(stops, after.option, t);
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
		schedule(stops, plan.exit(), leave);

		stops.sort(Comparator.comparingInt(s -> s[0]));
		boolean[] checked = checkedNow.clone();
		boolean rerolled = from >= MineRules.REROLL_TICK;
		int flips = 0;
		int checkPoints = 0;
		for (int[] s : stops)
		{
			if (!rerolled && s[0] >= MineRules.REROLL_TICK)
			{
				rerolled = true;
				Arrays.fill(checked, false);
			}
			if (s[1] == TripOption.Kind.TOGGLE.ordinal())
			{
				toggles.add(new int[]{s[0], s[2]});
				flips++;
			}
			else
			{
				checks.add(new int[]{s[0], s[2]});
				if (!checked[s[2]])
				{
					checked[s[2]] = true;
					checkPoints += Rewards.CHECK_POINTS;
				}
			}
		}
		this.bonusPoints = checkPoints + Rewards.FLIP_POINTS * Math.min(flips, Math.max(0, Rewards.MAX_FLIPS - progress.flipsUsed));
		this.valid = ok;
	}

	private static void schedule(List<int[]> stops, TripOption o, int leftAt)
	{
		for (int i = 0; i < o.stops(); i++)
		{
			stops.add(new int[]{leftAt + ceil(o.offsets[i]), o.kinds[i].ordinal(), o.targets[i]});
		}
	}

	static int ceil(double ticks)
	{
		return (int) Math.ceil(ticks - 1e-9);
	}

	/** The chamber status over time; toggles sharing a tick become one change. */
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
		return p;
	}

}
