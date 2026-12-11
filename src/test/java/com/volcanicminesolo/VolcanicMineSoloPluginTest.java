package com.volcanicminesolo;

import net.runelite.client.RuneLite;
import net.runelite.client.externalplugins.ExternalPluginManager;

public class VolcanicMineSoloPluginTest
{
	public static void main(String[] args) throws Exception
	{
		ExternalPluginManager.loadBuiltin(VolcanicMineSoloPlugin.class);
		RuneLite.main(args);
	}
}