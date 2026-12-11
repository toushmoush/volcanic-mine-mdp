package com.volcanicminemdp;

import com.google.inject.Provides;
import java.io.IOException;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.concurrent.ScheduledExecutorService;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.Actor;
import net.runelite.api.ChatMessageType;
import net.runelite.api.Client;
import net.runelite.api.EquipmentInventorySlot;
import net.runelite.api.GameObject;
import net.runelite.api.GameState;
import net.runelite.api.Item;
import net.runelite.api.ItemContainer;
import net.runelite.api.NPC;
import net.runelite.api.Player;
import net.runelite.api.Skill;
import net.runelite.api.coords.LocalPoint;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.ChatMessage;
import net.runelite.api.events.GameObjectDespawned;
import net.runelite.api.events.GameObjectSpawned;
import net.runelite.api.events.GameStateChanged;
import net.runelite.api.events.GameTick;
import net.runelite.api.events.HitsplatApplied;
import net.runelite.api.events.NpcChanged;
import net.runelite.api.events.NpcDespawned;
import net.runelite.api.events.NpcSpawned;
import net.runelite.api.events.StatChanged;
import net.runelite.api.events.VarbitChanged;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.util.Filepath;

@Slf4j
@PluginDescriptor(
	name = "Volcanic Mine Solo",
	internalName = "volcanic-mine-mdp",
	description = "Collapse risk and route advice for solo Volcanic Mine",
	tags = {"volcanic", "mine", "vm", "mining", "fossil island"}
)
public class VolcanicMineMdpPlugin extends Plugin
{
	private static final int[] VARBITS = {
		VarbitID.FOSSIL_MINE_PROGRESS_STATUS,
		VarbitID.FOSSIL_MINE_TIME_REMAINING,
		VarbitID.FOSSIL_MINE_NUMBERPLAYERS,
		VarbitID.FOSSIL_MINE_STARTED_LATE,
		VarbitID.FOSSIL_MINE_CURRENT_STABILITY,
		VarbitID.FOSSIL_MINE_CHAMBER_STATUS,
		VarbitID.FOSSIL_MINE_VENTA_STATUS,
		VarbitID.FOSSIL_MINE_VENTB_STATUS,
		VarbitID.FOSSIL_MINE_VENTC_STATUS,
		VarbitID.FOSSIL_MINE_TEMP_PTS,
	};

	@Inject
	private Client client;

	@Inject
	private VolcanicMineMdpConfig config;

	@Inject
	private ScheduledExecutorService executor;

	/** The game being recorded, or null. Only touched on the client thread. */
	private Trace trace;
	private WorldPoint lastPosition;
	private int lastAnimation;

	@Provides
	VolcanicMineMdpConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(VolcanicMineMdpConfig.class);
	}

	@Override
	protected void shutDown()
	{
		finishTrace("plugin stopped");
	}

	@Subscribe
	public void onVarbitChanged(VarbitChanged event)
	{
		int id = event.getVarbitId();
		String name = varbitName(id);
		if (name == null)
		{
			return;
		}

		boolean phase = id == VarbitID.FOSSIL_MINE_PROGRESS_STATUS;
		if (phase && event.getValue() != 0 && trace == null && config.recordTraces())
		{
			startTrace();
		}
		if (trace != null)
		{
			trace.add(client.getTickCount(), "var", name, event.getValue());
		}
		if (phase && event.getValue() == 0)
		{
			finishTrace("left");
		}
	}

	@Subscribe
	public void onGameTick(GameTick event)
	{
		Player player = client.getLocalPlayer();
		if (trace == null || player == null)
		{
			return;
		}

		WorldPoint position = worldPoint(player.getLocalLocation());
		if (position != null && !position.equals(lastPosition))
		{
			lastPosition = position;
			trace.add(client.getTickCount(), "pos", position.getX(), position.getY(), position.getPlane());
		}

		int animation = player.getAnimation();
		if (animation != lastAnimation)
		{
			lastAnimation = animation;
			trace.add(client.getTickCount(), "anim", animation);
		}
	}

	@Subscribe
	public void onChatMessage(ChatMessage event)
	{
		// Game messages only: never record other players' chat.
		ChatMessageType type = event.getType();
		if (trace != null && (type == ChatMessageType.GAMEMESSAGE || type == ChatMessageType.SPAM
			|| type == ChatMessageType.MESBOX || type == ChatMessageType.ENGINE))
		{
			trace.add(client.getTickCount(), "chat", type.name(), event.getMessage());
		}
	}

	@Subscribe
	public void onStatChanged(StatChanged event)
	{
		if (trace != null && event.getSkill() == Skill.MINING)
		{
			// Level and boosted level too, so boosts (e.g. the dragon pickaxe special) show up.
			trace.add(client.getTickCount(), "xp", event.getXp(), event.getLevel(), event.getBoostedLevel());
		}
	}

	@Subscribe
	public void onHitsplatApplied(HitsplatApplied event)
	{
		Actor actor = event.getActor();
		if (trace != null && actor != null && actor == client.getLocalPlayer())
		{
			trace.add(client.getTickCount(), "hit", event.getHitsplat().getAmount(),
				event.getHitsplat().getHitsplatType());
		}
	}

	@Subscribe
	public void onNpcSpawned(NpcSpawned event)
	{
		recordNpc("npc+", event.getNpc());
	}

	@Subscribe
	public void onNpcDespawned(NpcDespawned event)
	{
		recordNpc("npc-", event.getNpc());
	}

	@Subscribe
	public void onNpcChanged(NpcChanged event)
	{
		if (trace != null)
		{
			trace.add(client.getTickCount(), "npc~", event.getNpc().getIndex(), event.getOld().getId(),
				event.getNpc().getId());
		}
	}

	@Subscribe
	public void onGameObjectSpawned(GameObjectSpawned event)
	{
		recordObject("obj+", event.getGameObject());
	}

	@Subscribe
	public void onGameObjectDespawned(GameObjectDespawned event)
	{
		recordObject("obj-", event.getGameObject());
	}

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		GameState state = event.getGameState();
		if (state == GameState.LOGIN_SCREEN || state == GameState.HOPPING)
		{
			finishTrace(state.name().toLowerCase());
		}
		else if (trace != null && state == GameState.LOADING)
		{
			trace.add(client.getTickCount(), "load");
		}
	}

	private void startTrace()
	{
		trace = new Trace(Instant.now());
		lastPosition = null;
		lastAnimation = Integer.MIN_VALUE;
		int tick = client.getTickCount();
		trace.add(tick, "meta", "instanced", client.getTopLevelWorldView().isInstance());
		trace.add(tick, "meta", "mining", client.getRealSkillLevel(Skill.MINING),
			client.getBoostedSkillLevel(Skill.MINING));
		recordPickaxes(tick);
		for (int varbit : VARBITS)
		{
			trace.add(tick, "var0", varbitName(varbit), client.getVarbitValue(varbit));
		}
		log.debug("Started Volcanic Mine trace {}", trace.fileName());
	}

	/** The hit rate depends on the pickaxe, so note every pickaxe worn or carried. */
	private void recordPickaxes(int tick)
	{
		ItemContainer worn = client.getItemContainer(InventoryID.WORN);
		if (worn != null)
		{
			Item weapon = worn.getItem(EquipmentInventorySlot.WEAPON.getSlotIdx());
			if (weapon != null)
			{
				recordIfPickaxe(tick, "worn", weapon.getId());
			}
		}
		ItemContainer inventory = client.getItemContainer(InventoryID.INV);
		if (inventory != null)
		{
			for (Item item : inventory.getItems())
			{
				recordIfPickaxe(tick, "inventory", item.getId());
			}
		}
	}

	private void recordIfPickaxe(int tick, String where, int itemId)
	{
		if (itemId <= 0)
		{
			return;
		}
		String name = client.getItemDefinition(itemId).getName();
		if (name.toLowerCase().contains("pickaxe"))
		{
			trace.add(tick, "meta", "pickaxe", where, itemId, name);
		}
	}

	private void finishTrace(String reason)
	{
		if (trace == null)
		{
			return;
		}
		trace.add(client.getTickCount(), "end", reason);
		String fileName = trace.fileName();
		String text = trace.text();
		trace = null;
		executor.execute(() -> saveTrace(fileName, text));
	}

	private void saveTrace(String fileName, String text)
	{
		try
		{
			Filepath dir = getPluginDirectory().joinSegment("traces");
			dir.createDirectories();
			dir.joinSegment(fileName).write(text, StandardOpenOption.CREATE_NEW);
			log.debug("Saved Volcanic Mine trace {}", fileName);
		}
		catch (IOException e)
		{
			log.warn("Could not save Volcanic Mine trace {}", fileName, e);
		}
	}

	private void recordNpc(String kind, NPC npc)
	{
		if (trace == null)
		{
			return;
		}
		WorldPoint p = worldPoint(npc.getLocalLocation());
		trace.add(client.getTickCount(), kind, npc.getIndex(), npc.getId(),
			p == null ? "" : p.getX(), p == null ? "" : p.getY(), p == null ? "" : p.getPlane());
	}

	private void recordObject(String kind, GameObject object)
	{
		// Objects spawned while a scene loads are the static scene; record only changes in play.
		if (trace == null || client.getGameState() != GameState.LOGGED_IN)
		{
			return;
		}
		WorldPoint p = worldPoint(object.getLocalLocation());
		trace.add(client.getTickCount(), kind, object.getId(),
			p == null ? "" : p.getX(), p == null ? "" : p.getY(), p == null ? "" : p.getPlane());
	}

	/** Map instance coordinates back to the real map, so positions compare across games. */
	private WorldPoint worldPoint(LocalPoint local)
	{
		return local == null ? null : WorldPoint.fromLocalInstance(client, local);
	}

	private static String varbitName(int varbitId)
	{
		switch (varbitId)
		{
			case VarbitID.FOSSIL_MINE_TEMP_PTS:
				return "points";
			case VarbitID.FOSSIL_MINE_STARTED_LATE:
				return "startedLate"; // has not changed in any trace yet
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
				return "phase"; // 1 lobby, 2 game, 3 after the 0:30 eruption, 0 outside
			case VarbitID.FOSSIL_MINE_TIME_REMAINING:
				return "timeRemaining"; // game ticks; the client sees it change every 6 ticks
			default:
				return null;
		}
	}
}
