package com.volcanicminemdp.engine;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Whether a lava beast is alive, from its spawns and despawns as the client sees them (NPC 7817,
 * {@code NpcID.FOSSIL_MINE_LAVABEAST}): a stability update gets +1 when none is
 * ({@link MineRules#NO_BEAST_BONUS}). Fed one tick at a time; {@link #endTick} closes a tick once
 * all it showed is in.
 * <ul>
 * <li>On an update tick a beast that spawns then does not count yet, and one that despawns then
 * no longer does.</li>
 * <li>A scene reload despawns every NPC the client holds, so despawns on a reload tick are not
 * deaths (in one game the beast was "lost" that way and the next update fits only with it
 * alive). After a reload the client spawns it again under the same index.</li>
 * </ul>
 */
public final class LavaBeasts
{
	/** Each beast's NPC index and the tick it was first seen. */
	private final Map<Integer, Integer> alive = new HashMap<>();
	private final List<Integer> leaving = new ArrayList<>();
	private boolean reload;

	public void spawned(int tick, int index)
	{
		alive.putIfAbsent(index, tick);
	}

	public void despawned(int index)
	{
		leaving.add(index);
	}

	/** The scene reloaded this tick. */
	public void reloaded()
	{
		reload = true;
	}

	/** All of a tick's spawns, despawns and reloads are in. */
	public void endTick()
	{
		if (!reload)
		{
			for (int index : leaving)
			{
				alive.remove(index);
			}
		}
		leaving.clear();
		reload = false;
	}

	/** Whether a beast counts at an update on {@code tick}: one seen before it and still alive. */
	public boolean aliveAt(int tick)
	{
		for (int since : alive.values())
		{
			if (since < tick)
			{
				return true;
			}
		}
		return false;
	}
}
