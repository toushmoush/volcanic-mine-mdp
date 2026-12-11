package com.volcanicminemdp;

import net.runelite.client.RuneLite;
import net.runelite.client.externalplugins.ExternalPluginManager;

public class VolcanicMineMdpPluginTest
{
	public static void main(String[] args) throws Exception
	{
		ExternalPluginManager.loadBuiltin(VolcanicMineMdpPlugin.class);
		RuneLite.main(args);
	}
}