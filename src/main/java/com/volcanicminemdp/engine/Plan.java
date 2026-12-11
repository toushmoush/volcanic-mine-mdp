package com.volcanicminemdp.engine;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * An open-loop plan for the rest of the game: which trips to make and how to leave. AT trips have
 * a start tick; START and AFTER trips happen when their moment comes (the game start, the end of
 * their stage), which the {@link Timeline} works out. Immutable.
 */
public final class Plan
{
	/** A trip and, for AT trips, the tick it leaves the boulder (-1 otherwise). */
	public static final class Choice
	{
		public final TripOption option;
		public final int start;

		Choice(TripOption option, int start)
		{
			this.option = option;
			this.start = start;
		}

		@Override
		public String toString()
		{
			return start >= 0 ? option + " (go at " + start + ")" : option.toString();
		}
	}

	/**
	 * One trip as the plan is timed now: when it sets off, and for each of its stops the tick it is
	 * made (-1 if already behind the player: a start trip planned after the game began) and
	 * whether it is a change made only if the trip's own check says so.
	 */
	public static final class Step
	{
		public final Choice choice;
		public final int departs;
		public final int[] ticks;
		public final boolean[] ifNeeded;

		Step(Choice choice, int departs, int[] ticks, boolean[] ifNeeded)
		{
			this.choice = choice;
			this.departs = departs;
			this.ticks = ticks;
			this.ifNeeded = ifNeeded;
		}
	}

	private final List<Choice> choices;
	private final TripOption exit;

	private Plan(List<Choice> choices, TripOption exit)
	{
		this.choices = choices;
		this.exit = exit;
	}

	/** Keep mining and leave at the end the given way. */
	public static Plan stay(TripOption exit)
	{
		return new Plan(Collections.emptyList(), exit);
	}

	/** This plan plus a trip. {@code start} is the leaving tick for AT trips, ignored otherwise. */
	public Plan with(TripOption option, int start)
	{
		if (option.anchor == TripOption.Anchor.EXIT)
		{
			throw new IllegalArgumentException("use leaving() for exits");
		}
		for (Choice c : choices)
		{
			boolean sameMoment = c.option.anchor == option.anchor && c.option.anchor != TripOption.Anchor.AT
				&& c.option.stage == option.stage;
			if (sameMoment)
			{
				throw new IllegalArgumentException("two trips for one moment: " + c.option + ", " + option);
			}
		}
		List<Choice> c = new ArrayList<>(choices);
		c.add(new Choice(option, option.anchor == TripOption.Anchor.AT ? start : -1));
		return new Plan(Collections.unmodifiableList(c), exit);
	}

	/** This plan, leaving the game a different way. */
	public Plan leaving(TripOption exit)
	{
		if (exit.anchor != TripOption.Anchor.EXIT)
		{
			throw new IllegalArgumentException("not an exit: " + exit);
		}
		return new Plan(choices, exit);
	}

	public List<Choice> choices()
	{
		return choices;
	}

	public TripOption exit()
	{
		return exit;
	}

	Choice find(TripOption.Anchor anchor, int stage)
	{
		for (Choice c : choices)
		{
			if (c.option.anchor == anchor && (anchor == TripOption.Anchor.START || c.option.stage == stage))
			{
				return c;
			}
		}
		return null;
	}

	@Override
	public String toString()
	{
		StringBuilder s = new StringBuilder();
		for (Choice c : choices)
		{
			s.append(s.length() == 0 ? "" : "; ").append(c);
		}
		return (s.length() == 0 ? "keep mining" : s) + "; " + exit;
	}
}
