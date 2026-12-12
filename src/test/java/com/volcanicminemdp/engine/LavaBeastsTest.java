package com.volcanicminemdp.engine;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

public class LavaBeastsTest
{
	@Test
	public void aBeastCountsFromTheTickAfterItSpawnsUntilItDespawns()
	{
		LavaBeasts b = new LavaBeasts();
		b.spawned(24, 7);
		b.endTick();
		// An update on its spawn tick does not count it yet; the next tick does.
		assertFalse(b.aliveAt(24));
		assertTrue(b.aliveAt(25));
		b.despawned(7);
		b.endTick();
		// One that despawns on an update tick no longer counts there.
		assertFalse(b.aliveAt(50));
	}

	@Test
	public void aDespawnOnASceneReloadIsNotADeath()
	{
		LavaBeasts b = new LavaBeasts();
		b.spawned(40, 7);
		b.endTick();
		b.reloaded();
		b.despawned(7);
		b.endTick();
		assertTrue(b.aliveAt(100));
		// The client spawns it again after the reload: still the same beast, still counted.
		b.spawned(101, 7);
		b.endTick();
		assertTrue(b.aliveAt(101));
	}
}
