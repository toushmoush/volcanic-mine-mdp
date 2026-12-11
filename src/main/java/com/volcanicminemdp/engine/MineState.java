package com.volcanicminemdp.engine;

/** The complete state of a solo Volcanic Mine game at one tick. Immutable. */
public final class MineState
{
	private final int elapsed;
	private final int ventA;
	private final int ventB;
	private final int ventC;
	private final int chambers;
	private final int stability;

	public MineState(int elapsed, int ventA, int ventB, int ventC, int chambers, int stability)
	{
		this.elapsed = elapsed;
		this.ventA = vent(ventA);
		this.ventB = vent(ventB);
		this.ventC = vent(ventC);
		this.chambers = chambers;
		this.stability = stability;
	}

	/** The state when the game starts. */
	public static MineState start(int ventA, int ventB, int ventC, int chambers)
	{
		return new MineState(0, ventA, ventB, ventC, chambers, MineRules.START_STABILITY);
	}

	public MineState withChambers(int chambers)
	{
		return new MineState(elapsed, ventA, ventB, ventC, chambers, stability);
	}

	/** New vent values, as at the 5:00 re-roll. */
	public MineState withVents(int ventA, int ventB, int ventC)
	{
		return new MineState(elapsed, ventA, ventB, ventC, chambers, stability);
	}

	public int elapsed()
	{
		return elapsed;
	}

	public int ventA()
	{
		return ventA;
	}

	public int ventB()
	{
		return ventB;
	}

	public int ventC()
	{
		return ventC;
	}

	public int chambers()
	{
		return chambers;
	}

	public boolean blocked(int chamberBit)
	{
		return (chambers & chamberBit) != 0;
	}

	public int stability()
	{
		return stability;
	}

	/** Assumed: the mine collapses when stability reaches 0. Not yet observed in a trace. */
	public boolean collapsed()
	{
		return stability <= 0;
	}

	@Override
	public boolean equals(Object o)
	{
		if (!(o instanceof MineState))
		{
			return false;
		}
		MineState s = (MineState) o;
		return elapsed == s.elapsed && ventA == s.ventA && ventB == s.ventB && ventC == s.ventC
			&& chambers == s.chambers && stability == s.stability;
	}

	@Override
	public int hashCode()
	{
		int h = elapsed;
		h = 31 * h + ventA;
		h = 31 * h + ventB;
		h = 31 * h + ventC;
		h = 31 * h + chambers;
		return 31 * h + stability;
	}

	@Override
	public String toString()
	{
		return "MineState{t=" + elapsed + " A=" + ventA + " B=" + ventB + " C=" + ventC
			+ " chambers=" + chambers + " stability=" + stability + "}";
	}

	private static int vent(int value)
	{
		if (value < MineRules.VENT_MIN || value > MineRules.VENT_MAX)
		{
			throw new IllegalArgumentException("vent value out of range: " + value);
		}
		return value;
	}
}
