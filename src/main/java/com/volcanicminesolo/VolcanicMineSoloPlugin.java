package com.volcanicminesolo;

import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Client;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;

@Slf4j
@PluginDescriptor(
	name = "Volcanic Mine Solo",
	description = "Collapse risk and route advice for solo Volcanic Mine",
	tags = {"volcanic", "mine", "vm", "mining", "fossil island"}
)
public class VolcanicMineSoloPlugin extends Plugin
{
	@Inject
	private Client client;

	@Override
	protected void startUp()
	{
		log.debug("Volcanic Mine Solo started");
	}

	@Override
	protected void shutDown()
	{
		log.debug("Volcanic Mine Solo stopped");
	}

	@Subscribe
	public void onVarbitChanged(VarbitChanged event)
	{
		String name = varbitName(event.getVarbitId());
		if (name != null)
		{
			log.debug("tick {} {} = {}", client.getTickCount(), name, event.getValue());
		}
	}

	// Value meanings below come from the community plugins and are unconfirmed here; the first
	// dev-client run should check them with --debug or the Var Inspector.
	private static String varbitName(int varbitId)
	{
		switch (varbitId)
		{
			case VarbitID.FOSSIL_MINE_TEMP_PTS:
				return "points";
			case VarbitID.FOSSIL_MINE_STARTED_LATE:
				return "startedLate"; // not used by any existing plugin
			case VarbitID.FOSSIL_MINE_CHAMBER_STATUS:
				return "chamberStatus"; // blocked chambers: A=1, B=2, C=4
			case VarbitID.FOSSIL_MINE_NUMBERPLAYERS:
				return "playerCount";
			case VarbitID.FOSSIL_MINE_CURRENT_STABILITY:
				return "stability";
			case VarbitID.FOSSIL_MINE_VENTA_STATUS:
				return "ventA"; // 127 until the vent is checked
			case VarbitID.FOSSIL_MINE_VENTB_STATUS:
				return "ventB";
			case VarbitID.FOSSIL_MINE_VENTC_STATUS:
				return "ventC";
			case VarbitID.FOSSIL_MINE_PROGRESS_STATUS:
				return "progress";
			case VarbitID.FOSSIL_MINE_TIME_REMAINING:
				return "timeRemaining";
			default:
				return null;
		}
	}
}
