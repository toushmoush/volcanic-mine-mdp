package com.volcanicminemdp.engine;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Recommends what to do next, by expected Mining XP, without ever accepting a real chance of death.
 *
 * <p>Receding horizon: it scores a set of open-loop plans for the rest of the game (stay, or one or
 * two trips from the player's {@link PlayerModel}, plus how to leave), recommends the best, and
 * runs again as the game moves on, so only a plan's next step is ever acted on.
 *
 * <p>Death is not traded against XP. Dying loses the points (most of a game's XP) and the player's
 * life, so a plan may only stay in the mine while the chance that stability has fallen below a
 * safety floor stays under a small limit, counting the walk out. A plan that would pass the limit
 * gets a leave-by time instead: the latest the player can stop mining and still be out in time.
 * Risky plans therefore pay for their risk in lost mining, never in death. The floor is a margin
 * for what the model does not know (unmodelled events, prior ranges, placeholder timings).
 *
 * <p>Value = in-game XP expected before leaving + 3.8 XP per point (with the XP bonus) times the
 * points held when out: those already held, mining until leaving, flips (50 each while any of the
 * 6 remain) and checks of unchecked vents (50 each).
 *
 * <p>Known simplifications:
 * <ul>
 * <li>Open loop: a plan does not react to what it will learn, so a vent check is worth only its
 * points.</li>
 * <li>Risk is known only to the end of the current half; toggles after it are decided later and
 * not proposed, and the second half is assumed survivable (the player can always leave).</li>
 * <li>Leaving takes the exit's time from wherever the player is; the notes only time it from
 * stage 5.</li>
 * </ul>
 */
public final class Planner
{
	public static final class Settings
	{
		public static final Settings DEFAULT = new Settings(150, 10, 0.001, 10,
			new Risk.Settings(Risk.Settings.DEFAULT.eventProbability, 4_000, 1));

		final int lookahead;
		final int step;
		final double maxRisk;
		final int safetyFloor;
		final Risk.Settings risk;

		/**
		 * @param lookahead   how far ahead a mid-stage trip may start
		 * @param step        spacing of mid-stage trip start times
		 * @param maxRisk     the most chance of stability falling below the floor a plan may accept
		 * @param safetyFloor the stability treated as death for {@code maxRisk}; 1 is collapse itself
		 * @param risk        runs used to score every plan
		 */
		public Settings(int lookahead, int step, double maxRisk, int safetyFloor, Risk.Settings risk)
		{
			if (lookahead < 0 || step < 1 || !(maxRisk >= 0 && maxRisk < 1) || safetyFloor < 1)
			{
				throw new IllegalArgumentException("bad planner settings");
			}
			this.lookahead = lookahead;
			this.step = step;
			this.maxRisk = maxRisk;
			this.safetyFloor = safetyFloor;
			this.risk = risk;
		}
	}

	/** One scored plan. */
	public static final class Option
	{
		public final Plan plan;
		/** Expected Mining XP from now on. */
		public final double value;
		/** Chance stability falls below the safety floor before the player is out (or the half ends). */
		public final double risk;
		/** Chance of collapse in the same window. */
		public final double collapse;
		/** The last tick of mining before walking out. */
		public final int leave;
		/** Whether the leave time is forced early by risk. */
		public final boolean forced;
		/** Expected points when out. */
		public final double points;
		/** Whether {@code risk} is within the limit. */
		public final boolean safe;

		private Option(Plan plan, double value, double risk, double collapse, int leave, boolean forced, double points, boolean safe)
		{
			this.plan = plan;
			this.value = value;
			this.risk = risk;
			this.collapse = collapse;
			this.leave = leave;
			this.forced = forced;
			this.points = points;
			this.safe = safe;
		}

		@Override
		public String toString()
		{
			return String.format("%s: %.0f XP, %.0f points, P(below floor) %.4f%s%s", plan, value, points, risk,
				forced ? ", LEAVE BY " + leave : "", safe ? "" : " UNSAFE");
		}
	}

	public static final class Recommendation
	{
		/** Safe plans best first, then unsafe ones least risky first. */
		public final List<Option> ranked;
		/** Keep mining with no trips and leave at the end (with a forced leave time if needed). */
		public final Option stay;
		/** Walk out now. */
		public final Option leaveNow;

		private Recommendation(List<Option> ranked, Option stay, Option leaveNow)
		{
			this.ranked = ranked;
			this.stay = stay;
			this.leaveNow = leaveNow;
		}

		public Option best()
		{
			return ranked.get(0);
		}
	}

	private Planner()
	{
	}

	public static Recommendation plan(VentFilter belief, Progress progress, PlayerModel m, Settings s)
	{
		int now = belief.elapsed();
		int horizon = Risk.horizonFor(now);
		Risk.Runs runs = Risk.draw(belief, s.risk);
		boolean[] checked = {belief.checked(0), belief.checked(1), belief.checked(2)};
		Plan base = Plan.stay(m.fastestExit());

		List<Plan> singles = new ArrayList<>();
		for (TripOption o : m.trips)
		{
			switch (o.anchor)
			{
				case START:
					if (now == 0)
					{
						singles.add(base.with(o, -1));
					}
					break;
				case AT:
					if (o.stage == progress.stage)
					{
						for (int t = now + 1; t <= now + s.lookahead; t += s.step)
						{
							singles.add(base.with(o, t));
						}
					}
					break;
				case AFTER:
					if (o.stage >= progress.stage)
					{
						singles.add(base.with(o, -1));
					}
					break;
				default:
					break;
			}
		}
		List<Plan> plans = new ArrayList<>(singles);
		for (int i = 0; i < singles.size(); i++)
		{
			for (int j = i + 1; j < singles.size(); j++)
			{
				Plan a = singles.get(i);
				Plan b = singles.get(j);
				boolean bothAt = a.choices().get(0).option.anchor == TripOption.Anchor.AT
					&& b.choices().get(0).option.anchor == TripOption.Anchor.AT;
				if (bothAt)
				{
					continue; // two returns from one stage: rarely sensible, and many
				}
				try
				{
					plans.add(a.with(b.choices().get(0).option, b.choices().get(0).start));
				}
				catch (IllegalArgumentException sameMoment)
				{
					// two trips for one stage change
				}
			}
		}
		plans.add(0, base);
		if (now >= MineRules.REROLL_TICK)
		{
			// Leaving past the vents can earn check points; only the second half's exit is planned.
			int n = plans.size();
			for (TripOption o : m.trips)
			{
				if (o.anchor == TripOption.Anchor.EXIT && o != base.exit())
				{
					for (int i = 0; i < n; i++)
					{
						plans.add(plans.get(i).leaving(o));
					}
				}
			}
		}

		List<Option> options = new ArrayList<>(plans.size());
		Option stay = null;
		for (Plan p : plans)
		{
			Option o = score(p, runs, horizon, progress, m, now, checked, s, -1);
			if (o != null)
			{
				options.add(o);
				if (p == base)
				{
					stay = o;
				}
			}
		}
		Option leaveNow = score(base, runs, horizon, progress, m, now, checked, s, now);
		options.add(leaveNow);
		options.sort(Comparator.comparing((Option o) -> !o.safe)
			.thenComparingDouble(o -> o.safe ? -o.value : o.risk));
		return new Recommendation(options, stay, leaveNow);
	}

	/**
	 * Scores a plan, leaving at {@code leaveAt}, or if that is -1 at the natural time unless risk
	 * forces it earlier. Null if the plan cannot be carried out, or has a trip stop past the horizon:
	 * those are decisions for the next half, made when it comes.
	 */
	static Option score(Plan p, Risk.Runs runs, int horizon, Progress progress, PlayerModel m, int now,
		boolean[] checked, Settings s, int leaveAt)
	{
		int natural = Timeline.naturalLeave(p.exit());
		int leave = leaveAt >= 0 ? leaveAt : natural;
		Timeline tl = new Timeline(progress, m, p, now, leave, checked);
		if (!tl.valid || tl.lastStop > horizon)
		{
			return null;
		}
		Risk.Result r = Risk.evaluate(runs, tl.chamberPlan(progress.chambers), horizon, s.safetyFloor);
		int exit = Timeline.ceil(p.exit().total);

		// Cumulative chance of having been below the floor, by tick.
		double[] below = new double[horizon + 1];
		double acc = 0;
		for (int t = now; t <= horizon; t++)
		{
			acc += r.belowFloorAt(t);
			below[t] = acc;
		}
		boolean forced = false;
		if (leaveAt < 0 && below[horizon] > s.maxRisk)
		{
			int latest = -1;
			for (int t = Math.min(natural, horizon); t >= now; t--)
			{
				if (below[Math.min(t + exit, horizon)] <= s.maxRisk)
				{
					latest = t;
					break;
				}
			}
			leave = latest < 0 ? now : latest;
			forced = true;
			tl = new Timeline(progress, m, p, now, leave, checked);
			if (!tl.valid)
			{
				return null; // a planned stop would come after the forced leave
			}
		}

		int out = Math.min(leave + exit, horizon);
		double dead = 0;
		double inGame = 0;
		double gained = 0;
		for (int t = now + 1; t <= leave; t++)
		{
			inGame += (1 - dead) * tl.xp[t];
			gained += tl.points[t];
			dead += r.collapseAt(t);
		}
		double points = progress.points + gained + tl.bonusPoints;
		double survive = 1 - r.collapseBy(out);
		double value = inGame + Rewards.XP_PER_POINT * m.xpMultiplier * survive * points;
		double risk = below[out];
		return new Option(p, value, risk, r.collapseBy(out), leave, forced, points, risk <= s.maxRisk);
	}
}
