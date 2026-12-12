package com.volcanicminemdp.engine;

import java.util.ArrayList;
import java.util.List;

/**
 * One game as the client shows it, tick by tick: the vent filter and the player's progress, ready
 * to plan from. Fed what the client sees (varbits, chips, finished stages, earthquakes), each with
 * the client tick it was seen on, then told to {@link #advanceTo} a tick once everything for it is
 * in. No client dependencies, so recorded games replay through it exactly as the plugin feeds it.
 *
 * <p>Only games followed from the start are tracked: the filter needs every stability update.
 */
public final class LiveGame
{
	/** Phase varbit values: in the game proper, and after the eruption. */
	public static final int PHASE_GAME = 2;

	private final VentFilter.Settings settings;
	private final List<int[]> pending = new ArrayList<>(); // {tick, kind, value}
	private static final int VENT_A = 0;
	private static final int VENT_B = 1;
	private static final int VENT_C = 2;
	private static final int CHAMBERS = 3;
	private static final int STABILITY = 4;
	private static final int POINTS = 5;
	private static final int CHIP = 6;
	private static final int STAGE_DONE = 7;
	private static final int QUAKE = 8;
	private static final int BEAST_IN = 9;
	private static final int BEAST_OUT = 10;
	private static final int RELOAD = 11;
	private final LavaBeasts beasts = new LavaBeasts();

	private int t0 = -1;
	private int lastTick = Integer.MIN_VALUE;
	private VentFilter filter;
	private int ventA = VentFilter.UNKNOWN;
	private int ventB = VentFilter.UNKNOWN;
	private int ventC = VentFilter.UNKNOWN;
	private int chambers;
	private int stability = MineRules.START_STABILITY;
	private int points;
	private int flips;
	private int stage = 1;
	private int hitsLeft = Rewards.STAGE_HITS[0];

	/** The player whose game this is: their stage changes, and what the planner plans for. */
	public final PlayerModel model;

	public LiveGame(VentFilter.Settings settings, PlayerModel model)
	{
		this.settings = settings;
		this.model = model;
	}

	/** The game proper started on this tick (the phase varbit went to 2). */
	public void started(int tick)
	{
		if (t0 < 0)
		{
			t0 = tick;
			filter = VentFilter.atGameStart(settings);
		}
	}

	public void vent(int tick, int which, int value)
	{
		pending.add(new int[]{tick, VENT_A + which, value == 127 ? VentFilter.UNKNOWN : value});
	}

	public void chambers(int tick, int value)
	{
		pending.add(new int[]{tick, CHAMBERS, value});
	}

	public void stability(int tick, int value)
	{
		pending.add(new int[]{tick, STABILITY, value});
	}

	public void points(int tick, int value)
	{
		pending.add(new int[]{tick, POINTS, value});
	}

	/** A chip or ore fragment mined from the boulder. */
	public void chip(int tick)
	{
		pending.add(new int[]{tick, CHIP, 0});
	}

	/**
	 * Stage {@code finished} (1-5) is done: its floating boulder was seen. The same boulder can be
	 * seen again (it leaves the scene when the player walks off and spawns again when they come
	 * back), so this names the stage rather than counting sightings.
	 */
	public void stageDone(int tick, int finished)
	{
		pending.add(new int[]{tick, STAGE_DONE, finished});
	}

	/** The stage a floating boulder NPC marks as done (7808 for stage 1 ... 7816 for 5), else 0. */
	public static int stageFinishedBy(int npcId)
	{
		return npcId >= FIRST_FLOATING && npcId <= FIRST_FLOATING + 8 && (npcId - FIRST_FLOATING) % 2 == 0
			? (npcId - FIRST_FLOATING) / 2 + 1 : 0;
	}

	/** {@code NpcID.FOSSIL_MINING_BOULDER_GIANT_FLOATING}: stage 1 done; the next four, two apart. */
	private static final int FIRST_FLOATING = 7808;

	public void earthquake(int tick)
	{
		pending.add(new int[]{tick, QUAKE, 0});
	}

	/** A lava beast (NPC 7817) came into view under NPC index {@code index}. */
	public void beastSpawned(int tick, int index)
	{
		pending.add(new int[]{tick, BEAST_IN, index});
	}

	/** A lava beast left view or died. */
	public void beastDespawned(int tick, int index)
	{
		pending.add(new int[]{tick, BEAST_OUT, index});
	}

	/** The scene reloaded: its NPC despawns this tick are not deaths. */
	public void reloaded(int tick)
	{
		pending.add(new int[]{tick, RELOAD, 0});
	}

	/**
	 * Applies everything seen up to and including {@code tick}, stepping the filter through each
	 * game tick. Values seen before the game started set the starting state.
	 */
	public void advanceTo(int tick)
	{
		if (lastTick == Integer.MIN_VALUE)
		{
			lastTick = pending.isEmpty() ? tick - 1 : Math.min(tick, pending.get(0)[0]) - 1;
		}
		for (int t = lastTick + 1; t <= tick; t++)
		{
			boolean quake = false;
			for (int i = 0; i < pending.size(); )
			{
				int[] p = pending.get(i);
				if (p[0] > t)
				{
					i++;
					continue;
				}
				quake |= apply(t, p[1], p[2]);
				pending.remove(i);
			}
			beasts.endTick();
			int e = elapsed(t);
			if (filter != null && e >= 1 && e <= MineRules.ERUPTION_TICK && filter.elapsed() == e - 1)
			{
				filter.advance(chambers, quake, ventA, ventB, ventC, stability,
					beasts.aliveAt(t) ? VentFilter.BEAST : VentFilter.NO_BEAST);
			}
		}
		lastTick = Math.max(lastTick, tick);
	}

	private boolean apply(int t, int kind, int value)
	{
		switch (kind)
		{
			case VENT_A:
				ventA = value;
				break;
			case VENT_B:
				ventB = value;
				break;
			case VENT_C:
				ventC = value;
				break;
			case CHAMBERS:
				if (t0 >= 0 && t - t0 >= 1 && value != chambers)
				{
					flips++;
				}
				chambers = value;
				break;
			case STABILITY:
				stability = value;
				break;
			case POINTS:
				points = value;
				break;
			case CHIP:
				hitsLeft = Math.max(0, hitsLeft - 1);
				changeSince = -1;
				break;
			case STAGE_DONE:
				if (value >= stage)
				{
					stage = value + 1;
					hitsLeft = stage <= Rewards.STAGES ? Rewards.STAGE_HITS[stage - 1] : 0;
					changeSince = elapsed();
				}
				break;
			case QUAKE:
				return true;
			case BEAST_IN:
				beasts.spawned(t, value);
				break;
			case BEAST_OUT:
				beasts.despawned(value);
				break;
			case RELOAD:
				beasts.reloaded();
				break;
			default:
				break;
		}
		return false;
	}

	/** Ticks since the game proper started, on client tick {@code tick}; negative before. */
	private int elapsed(int tick)
	{
		return t0 < 0 ? -1 : tick - t0;
	}

	/** Whether the game proper is being followed. */
	public boolean tracking()
	{
		return filter != null;
	}

	/** Ticks since the game started, as far as the filter has got; -1 if not tracking. */
	public int elapsed()
	{
		return filter == null ? -1 : filter.elapsed();
	}

	public int stability()
	{
		return stability;
	}

	public int chambers()
	{
		return chambers;
	}

	public int stage()
	{
		return stage;
	}

	public int hitsLeft()
	{
		return hitsLeft;
	}

	/** The filter as it is now (the caller must not keep it across ticks; see {@link #snapshot}). */
	public VentFilter filter()
	{
		return filter;
	}

	/**
	 * The progress now. Between a stage's end and the first chip of the next, the rest of the
	 * stage change is still to come: planned from the moment a stage ends, the plan would
	 * otherwise start mining the next one at once.
	 */
	public Progress progress()
	{
		int change = changeSince < 0 || elapsed() < 0 ? 0 : Math.max(0, model.transitionTicks - (elapsed() - changeSince));
		return new Progress(points, flips, chambers, stage, hitsLeft, stage > Rewards.STAGES ? 0 : change);
	}

	/** The elapsed tick the last stage ended, while the next has not been chipped yet; else -1. */
	private int changeSince = -1;

	/** What a planner on another thread needs: a copy of the filter and the progress now. */
	public Snapshot snapshot()
	{
		return filter == null ? null : new Snapshot(filter.copy(), progress(), model);
	}

	public static final class Snapshot
	{
		public final VentFilter belief;
		public final Progress progress;
		public final PlayerModel model;

		Snapshot(VentFilter belief, Progress progress, PlayerModel model)
		{
			this.belief = belief;
			this.progress = progress;
			this.model = model;
		}
	}
}
