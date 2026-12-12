package com.volcanicminemdp.engine;

/**
 * The deterministic rules of a solo Volcanic Mine game, as confirmed by recorded traces (see
 * CLAUDE.md). Time is measured in ticks elapsed since the game started (the tick the phase varbit
 * goes from lobby to game), so the game runs from 0 to {@link #GAME_TICKS}.
 */
public final class MineRules
{
	public static final int GAME_TICKS = 1000;
	public static final int MOVE_PERIOD = 10;
	public static final int UPDATE_PERIOD = 25;
	/** The 5:00 mark: the stability update uses the old vents, then the vents re-roll instead of moving. */
	public static final int REROLL_TICK = 500;
	public static final int LAST_MOVE_TICK = 940;
	public static final int LAST_UPDATE_TICK = 925;
	/** The 0:30 mark: stability is set to {@link #ERUPTION_STABILITY}. */
	public static final int ERUPTION_TICK = 950;

	public static final int START_STABILITY = 50;
	/**
	 * The first update of the game (elapsed 25) came out exactly 1 above the formula in games 1 and 2,
	 * and exactly on it in game 4 (no start fits game 4 with the +1; six do without). The cause is
	 * unknown; any update can come out 1 high now and then ({@link VentFilter#PLUS_ONE}), most often
	 * the first, and now and then 1 low ({@link VentFilter#MINUS_ONE}). The filter weighs each;
	 * forward runs from before the first update assume the +1.
	 */
	public static final int FIRST_UPDATE_BONUS = 1;
	public static final int MAX_STABILITY = 100;
	public static final int ERUPTION_STABILITY = 5;

	public static final int VENT_MIN = 0;
	public static final int VENT_MAX = 100;
	public static final int BAND_LOW = 41;
	public static final int BAND_HIGH = 59;

	/** Chamber status bits: a set bit means the chamber is blocked and its vent drifts up. */
	public static final int CHAMBER_A = 1;
	public static final int CHAMBER_B = 2;
	public static final int CHAMBER_C = 4;

	private MineRules()
	{
	}

	public static boolean isMoveTick(int elapsed)
	{
		return elapsed > 0 && elapsed <= LAST_MOVE_TICK && elapsed % MOVE_PERIOD == 0 && elapsed != REROLL_TICK;
	}

	public static boolean isUpdateTick(int elapsed)
	{
		return elapsed > 0 && elapsed <= LAST_UPDATE_TICK && elapsed % UPDATE_PERIOD == 0;
	}

	/**
	 * Ticks of the 15-tick event cycle (elapsed = 15k + 10). When an event fires on one, it replaces
	 * that tick's vent move and stability update, if any. Earthquakes ("A sudden earthquake strikes
	 * the cavern!") are events; some events show no message. Every skipped move or update seen so far
	 * fell on one of these ticks.
	 */
	public static boolean isEventTick(int elapsed)
	{
		return elapsed > 0 && elapsed % 15 == 10;
	}

	public static boolean inBand(int vent)
	{
		return vent >= BAND_LOW && vent <= BAND_HIGH;
	}

	/** A vent's contribution to the stability change: ceil(16 * (50 - |50 - v|) / 50), 0 to 16. */
	public static int score(int vent)
	{
		int closeness = 50 - Math.abs(50 - vent);
		return (16 * closeness + 49) / 50;
	}

	public static int stabilityChange(int ventA, int ventB, int ventC)
	{
		return -25 + score(ventA) + score(ventB) + score(ventC);
	}

	/**
	 * One vent move: 2 (1 inside the band), less {@code slow}, up if the chamber is blocked and down
	 * otherwise, clamped to 0-100.
	 */
	public static int drift(int vent, boolean blocked, int slow)
	{
		int speed = Math.max((inBand(vent) ? 1 : 2) - slow, 0);
		int moved = blocked ? vent + speed : vent - speed;
		return Math.min(VENT_MAX, Math.max(VENT_MIN, moved));
	}
}
