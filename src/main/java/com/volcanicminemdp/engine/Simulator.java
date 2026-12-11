package com.volcanicminemdp.engine;

import static com.volcanicminemdp.engine.MineRules.CHAMBER_A;
import static com.volcanicminemdp.engine.MineRules.CHAMBER_B;
import static com.volcanicminemdp.engine.MineRules.CHAMBER_C;

/**
 * Advances a {@link MineState} tick by tick. Deterministic: everything random or chosen by the
 * player comes in from outside. The caller sets the chambers before each step, says whether an
 * event fired on an event tick, and supplies the new vents after stepping onto the 5:00 re-roll.
 */
public final class Simulator
{
	private Simulator()
	{
	}

	/**
	 * The state one tick later.
	 *
	 * @param event whether an event (such as an earthquake) fires this tick, replacing its vent move
	 *              and stability update; only allowed where {@link MineRules#isEventTick(int)} holds
	 */
	public static MineState step(MineState state, boolean event)
	{
		int elapsed = state.elapsed() + 1;
		if (elapsed > MineRules.GAME_TICKS)
		{
			throw new IllegalStateException("the game is over at tick " + MineRules.GAME_TICKS);
		}
		if (event && !MineRules.isEventTick(elapsed))
		{
			throw new IllegalArgumentException("tick " + elapsed + " is not an event tick");
		}

		int a = state.ventA();
		int b = state.ventB();
		int c = state.ventC();
		if (MineRules.isMoveTick(elapsed) && !event)
		{
			int moved = moveVents(a, b, c, state.chambers());
			a = ventA(moved);
			b = ventB(moved);
			c = ventC(moved);
		}
		int stability = nextStability(state.stability(), a, b, c, elapsed, event);
		return new MineState(elapsed, a, b, c, state.chambers(), stability);
	}

	/**
	 * One vent move, packed as {@code a << 16 | b << 8 | c}: order C, B, A, each seeing the others'
	 * values from before this move. Shared with {@link VentFilter}, which steps many states at once.
	 */
	static int moveVents(int a, int b, int c, int chambers)
	{
		int slowC = (MineRules.inBand(a) ? 1 : 0) + (MineRules.inBand(b) ? 1 : 0);
		int slowB = MineRules.inBand(a) ? 1 : 0;
		int newC = MineRules.drift(c, (chambers & CHAMBER_C) != 0, slowC);
		int newB = MineRules.drift(b, (chambers & CHAMBER_B) != 0, slowB);
		int newA = MineRules.drift(a, (chambers & CHAMBER_A) != 0, 0);
		return newA << 16 | newB << 8 | newC;
	}

	static int ventA(int packed)
	{
		return packed >>> 16;
	}

	static int ventB(int packed)
	{
		return packed >>> 8 & 0xff;
	}

	static int ventC(int packed)
	{
		return packed & 0xff;
	}

	/** Stability after tick {@code elapsed}, given the vents after that tick's move. */
	static int nextStability(int stability, int a, int b, int c, int elapsed, boolean event)
	{
		if (MineRules.isUpdateTick(elapsed) && !event)
		{
			int bonus = elapsed == MineRules.UPDATE_PERIOD ? MineRules.FIRST_UPDATE_BONUS : 0;
			return Math.min(MineRules.MAX_STABILITY, stability + MineRules.stabilityChange(a, b, c) + bonus);
		}
		if (elapsed == MineRules.ERUPTION_TICK)
		{
			return MineRules.ERUPTION_STABILITY;
		}
		return stability;
	}
}
