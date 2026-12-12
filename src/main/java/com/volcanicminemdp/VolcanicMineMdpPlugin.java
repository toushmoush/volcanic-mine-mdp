package com.volcanicminemdp;

import com.google.inject.Provides;
import com.volcanicminemdp.engine.LiveGame;
import com.volcanicminemdp.engine.MineRules;
import com.volcanicminemdp.engine.PlayerModel;
import com.volcanicminemdp.engine.Rewards;
import com.volcanicminemdp.engine.VentFilter;
import java.io.IOException;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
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
import net.runelite.api.gameval.NpcID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.ui.overlay.OverlayManager;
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

	private static final int[] VENTS = {
		VarbitID.FOSSIL_MINE_VENTA_STATUS, VarbitID.FOSSIL_MINE_VENTB_STATUS, VarbitID.FOSSIL_MINE_VENTC_STATUS,
	};
	private static final String EARTHQUAKE = "A sudden earthquake strikes the cavern!";
	/** The boulder floating to its next stage, one per finished stage. */
	/**
	 * The stage each floating boulder marks as done. The same boulder can spawn twice (it leaves
	 * the scene when the player walks off), so stages are named by it, not counted.
	 */
	private static final java.util.Map<Integer, Integer> FLOATING_BOULDERS = java.util.Map.of(
		NpcID.FOSSIL_MINING_BOULDER_GIANT_FLOATING, 1,
		NpcID.FOSSIL_MINING_BOULDER_LARGE_FLOATING, 2,
		NpcID.FOSSIL_MINING_BOULDER_MEDIUM_FLOATING, 3,
		NpcID.FOSSIL_MINING_BOULDER_SMALL_FLOATING, 4,
		NpcID.FOSSIL_MINING_BOULDER_TINY_FLOATING, 5);

	@Inject
	private Client client;

	@Inject
	private VolcanicMineMdpConfig config;

	@Inject
	private ScheduledExecutorService executor;

	@Inject
	private OverlayManager overlayManager;

	@Inject
	private VolcanicMineMdpOverlay overlay;

	/**
	 * The player the advice is for: their pace, stage changes and trip times. The one place the
	 * model is chosen; everything downstream takes it from the game.
	 */
	private static final PlayerModel PLAYER = PlayerModel.TRACE_2;

	/** The game being followed, or null. Changed on the client thread; read by the planner to drop stale plans. */
	private volatile LiveGame live;
	/** The latest advice, written by the planning thread and read by the overlay. */
	private volatile Advice advice;
	/** Plans one at a time, off the client thread (a plan takes a second or two). */
	private ExecutorService planner;
	private final AtomicBoolean planning = new AtomicBoolean();
	/** Whether something worth re-planning for happened since the last plan. */
	private boolean replan;
	private int plannedChambers = -1;
	private int plannedStage = -1;
	private final boolean[] plannedChecked = new boolean[3];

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
	protected void startUp()
	{
		planner = Executors.newSingleThreadExecutor(r ->
		{
			Thread t = new Thread(r, "volcanic-mine-planner");
			t.setDaemon(true);
			return t;
		});
		overlayManager.add(overlay);
	}

	@Override
	protected void shutDown()
	{
		overlayManager.remove(overlay);
		planner.shutdownNow();
		live = null;
		advice = null;
		finishTrace("plugin stopped");
	}

	/** Whether the player is in a Volcanic Mine game or its lobby. */
	boolean inGame()
	{
		return client.getVarbitValue(VarbitID.FOSSIL_MINE_PROGRESS_STATUS) != 0;
	}

	/** In the lobby, or the game just started: followed, but nothing to advise on yet. */
	boolean waiting()
	{
		return live != null && !live.tracking();
	}

	/** Whether this game has been followed from the start, so advice can be given. */
	boolean tracking()
	{
		return live != null && live.tracking();
	}

	Advice advice()
	{
		return advice;
	}

	/** Ticks since this game started, or -1 if no game is followed. */
	int elapsed()
	{
		LiveGame g = live;
		return g == null ? -1 : g.elapsed();
	}

	boolean planning()
	{
		return planning.get();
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
		follow(id, event.getValue());
	}

	/** Feeds the game being followed; starts following in the lobby or as the game starts. */
	private void follow(int id, int value)
	{
		int tick = client.getTickCount();
		if (id == VarbitID.FOSSIL_MINE_PROGRESS_STATUS)
		{
			if (value == 0)
			{
				live = null;
				advice = null;
				return;
			}
			if (live == null && (value == 1 || value == LiveGame.PHASE_GAME))
			{
				live = new LiveGame(VentFilter.Settings.DEFAULT, PLAYER);
				advice = null;
				replan = false;
				plannedChambers = -1;
				plannedStage = -1;
				java.util.Arrays.fill(plannedChecked, false);
				for (int v = 0; v < 3; v++)
				{
					live.vent(tick, v, client.getVarbitValue(VENTS[v]));
				}
				live.chambers(tick, client.getVarbitValue(VarbitID.FOSSIL_MINE_CHAMBER_STATUS));
				live.stability(tick, client.getVarbitValue(VarbitID.FOSSIL_MINE_CURRENT_STABILITY));
				live.points(tick, client.getVarbitValue(VarbitID.FOSSIL_MINE_TEMP_PTS));
			}
			if (value == LiveGame.PHASE_GAME)
			{
				live.started(tick);
			}
			return;
		}
		if (live == null)
		{
			return;
		}
		switch (id)
		{
			case VarbitID.FOSSIL_MINE_VENTA_STATUS:
				live.vent(tick, 0, value);
				break;
			case VarbitID.FOSSIL_MINE_VENTB_STATUS:
				live.vent(tick, 1, value);
				break;
			case VarbitID.FOSSIL_MINE_VENTC_STATUS:
				live.vent(tick, 2, value);
				break;
			case VarbitID.FOSSIL_MINE_CHAMBER_STATUS:
				live.chambers(tick, value);
				break;
			case VarbitID.FOSSIL_MINE_CURRENT_STABILITY:
				live.stability(tick, value);
				break;
			case VarbitID.FOSSIL_MINE_TEMP_PTS:
				live.points(tick, value);
				break;
			default:
				break;
		}
	}

	/** Re-plans at each stability update, and when a vent is checked or a chamber changes. */
	private void maybePlan()
	{
		if (!tracking() || !config.showAdvice())
		{
			return;
		}
		int e = live.elapsed();
		// After the last update only a finished boulder changes the advice (to head out).
		if (e < 1 || e >= MineRules.ERUPTION_TICK || e > MineRules.LAST_UPDATE_TICK && live.stage() <= Rewards.STAGES)
		{
			return;
		}
		// A finished stage too: the last one ends the mining, and the advice must say so.
		boolean changed = live.chambers() != plannedChambers || live.stage() != plannedStage;
		for (int v = 0; v < 3; v++)
		{
			changed |= live.filter().checked(v) != plannedChecked[v];
		}
		replan |= changed || MineRules.isUpdateTick(e) || advice == null;
		if (!replan || !planning.compareAndSet(false, true))
		{
			return;
		}
		replan = false;
		plannedChambers = live.chambers();
		plannedStage = live.stage();
		for (int v = 0; v < 3; v++)
		{
			plannedChecked[v] = live.filter().checked(v);
		}
		LiveGame.Snapshot snapshot = live.snapshot();
		int chambers = live.chambers();
		LiveGame game = live;
		Advice shown = advice;
		planner.execute(() ->
		{
			try
			{
				Advice a = Advice.work(snapshot, chambers, shown);
				// A plan finishing after its game ended (a plan takes a second or two) must not
				// show in the next game.
				if (live == game)
				{
					advice = a;
				}
			}
			catch (RuntimeException ex)
			{
				log.warn("Volcanic Mine planning failed", ex);
			}
			finally
			{
				planning.set(false);
			}
		});
	}

	@Subscribe
	public void onGameTick(GameTick event)
	{
		if (live != null)
		{
			// Everything seen on the previous tick is in; this tick's may still be arriving.
			live.advanceTo(client.getTickCount() - 1);
			maybePlan();
		}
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
		if (live != null && (type == ChatMessageType.GAMEMESSAGE || type == ChatMessageType.SPAM))
		{
			String message = event.getMessage();
			if (message.contains(EARTHQUAKE))
			{
				live.earthquake(client.getTickCount());
			}
			if (message.startsWith("You chip off a part of the boulder") || message.startsWith("You mine out one"))
			{
				live.chip(client.getTickCount());
			}
		}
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
		Integer finished = FLOATING_BOULDERS.get(event.getNpc().getId());
		if (live != null && finished != null)
		{
			live.stageDone(client.getTickCount(), finished);
		}
		// A stability update gets +1 while no lava beast is alive.
		if (live != null && event.getNpc().getId() == NpcID.FOSSIL_MINE_LAVABEAST)
		{
			live.beastSpawned(client.getTickCount(), event.getNpc().getIndex());
		}
	}

	@Subscribe
	public void onNpcDespawned(NpcDespawned event)
	{
		recordNpc("npc-", event.getNpc());
		if (live != null && event.getNpc().getId() == NpcID.FOSSIL_MINE_LAVABEAST)
		{
			live.beastDespawned(client.getTickCount(), event.getNpc().getIndex());
		}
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
		else if (state == GameState.LOADING)
		{
			if (trace != null)
			{
				trace.add(client.getTickCount(), "load");
			}
			if (live != null)
			{
				live.reloaded(client.getTickCount());
			}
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
