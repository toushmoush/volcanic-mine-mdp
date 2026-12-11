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
			// Order C, B, A, each seeing the others' values from before this move.
			int slowC = (MineRules.inBand(a) ? 1 : 0) + (MineRules.inBand(b) ? 1 : 0);
			int slowB = MineRules.inBand(a) ? 1 : 0;
			int newC = MineRules.drift(c, state.blocked(CHAMBER_C), slowC);
			int newB = MineRules.drift(b, state.blocked(CHAMBER_B), slowB);
			int newA = MineRules.drift(a, state.blocked(CHAMBER_A), 0);
			a = newA;
			b = newB;
			c = newC;
		}

		int stability = state.stability();
		if (MineRules.isUpdateTick(elapsed) && !event)
		{
			stability = Math.min(MineRules.MAX_STABILITY, stability + MineRules.stabilityChange(a, b, c));
		}
		else if (elapsed == MineRules.ERUPTION_TICK)
		{
			stability = MineRules.ERUPTION_STABILITY;
		}
		return new MineState(elapsed, a, b, c, state.chambers(), stability);
	}
}
