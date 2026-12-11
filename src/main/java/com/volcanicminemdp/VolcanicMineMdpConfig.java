package com.volcanicminemdp;

import net.runelite.client.config.Config;
import net.runelite.client.config.ConfigGroup;
import net.runelite.client.config.ConfigItem;

@ConfigGroup(VolcanicMineMdpConfig.GROUP)
public interface VolcanicMineMdpConfig extends Config
{
	String GROUP = "volcanicminemdp";

	@ConfigItem(
		keyName = "recordTraces",
		name = "Record games",
		description = "Save a log of each Volcanic Mine game (vents, stability, points, game messages,"
			+ " boulder and position events) to .runelite/plugin-data/volcanic-mine-mdp/traces",
		position = 0
	)
	default boolean recordTraces()
	{
		return false;
	}

	@ConfigItem(
		keyName = "showAdvice",
		name = "Show advice",
		description = "Show the vent estimates, the collapse risk and the recommended plan during a game",
		position = 1
	)
	default boolean showAdvice()
	{
		return true;
	}
}
