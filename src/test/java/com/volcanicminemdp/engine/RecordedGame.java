package com.volcanicminemdp.engine;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * What the client showed on each tick of a recorded game, indexed by ticks elapsed since the game
 * started (0 to the eruption): vents ({@link VentFilter#UNKNOWN} when unchecked), chambers,
 * stability, and whether an earthquake message appeared. Values are as at the end of the tick.
 */
final class RecordedGame
{
	private static final String EARTHQUAKE = "A sudden earthquake strikes the cavern!";
	/** {@code NpcID.FOSSIL_MINE_LAVABEAST}. */
	static final int LAVA_BEAST = 7817;

	final int t0;
	/** The elapsed tick the player left (the phase went to 0); the game's length if never seen. */
	final int leftAt;
	final int[] ventA = new int[MineRules.ERUPTION_TICK + 1];
	final int[] ventB = new int[MineRules.ERUPTION_TICK + 1];
	final int[] ventC = new int[MineRules.ERUPTION_TICK + 1];
	final int[] chambers = new int[MineRules.ERUPTION_TICK + 1];
	final int[] stability = new int[MineRules.ERUPTION_TICK + 1];
	final boolean[] earthquake = new boolean[MineRules.ERUPTION_TICK + 1];
	/** Points held, chamber flips made, boulder stage (6 when finished) and hits left in it. */
	final int[] points = new int[MineRules.ERUPTION_TICK + 1];
	final int[] flips = new int[MineRules.ERUPTION_TICK + 1];
	final int[] stage = new int[MineRules.ERUPTION_TICK + 1];
	final int[] hitsLeft = new int[MineRules.ERUPTION_TICK + 1];
	/** Whether the trace recorded chat at all (the first trace did not). */
	final boolean hasChat;
	/**
	 * Whether a lava beast counts at an update on each tick ({@link VentFilter#BEAST},
	 * {@link VentFilter#NO_BEAST}), by {@link LavaBeasts}; {@link VentFilter#BEAST_UNKNOWN}
	 * throughout for a trace without NPCs (the first).
	 */
	final int[] beast = new int[MineRules.ERUPTION_TICK + 1];

	private RecordedGame(List<int[]> vars, List<String> names, Set<Integer> quakeTicks, boolean hasChat)
	{
		this.hasChat = hasChat;
		int start = -1;
		for (int i = 0; i < vars.size(); i++)
		{
			if (names.get(i).equals("phase") && vars.get(i)[1] == 2)
			{
				start = vars.get(i)[0];
				break;
			}
		}
		if (start < 0)
		{
			throw new IllegalArgumentException("no game start in trace");
		}
		t0 = start;
		int out = MineRules.GAME_TICKS;
		for (int i = 0; i < vars.size(); i++)
		{
			if (names.get(i).equals("phase") && vars.get(i)[1] == 0 && vars.get(i)[0] > start)
			{
				out = vars.get(i)[0] - start;
				break;
			}
		}
		leftAt = out;

		int a = VentFilter.UNKNOWN;
		int b = VentFilter.UNKNOWN;
		int c = VentFilter.UNKNOWN;
		int ch = 0;
		int st = 0;
		int pts = 0;
		int fl = 0;
		int stg = 1;
		int left = Rewards.STAGE_HITS[0];
		LavaBeasts beasts = new LavaBeasts();
		boolean npcs = names.contains("npc");
		int i = 0;
		for (int e = -t0; e <= MineRules.ERUPTION_TICK; e++)
		{
			int tick = t0 + e;
			for (; i < vars.size() && vars.get(i)[0] <= tick; i++)
			{
				int value = vars.get(i)[1];
				switch (names.get(i))
				{
					case "ventA":
						a = vent(value);
						break;
					case "ventB":
						b = vent(value);
						break;
					case "ventC":
						c = vent(value);
						break;
					case "chamberStatus":
						if (e >= 1 && value != ch)
						{
							fl++;
						}
						ch = value;
						break;
					case "points":
						pts = value;
						break;
					case "hit":
						left = Math.max(0, left - 1);
						break;
					case "stageDone":
						// Named by its boulder, not counted: one boulder can be seen twice.
						if (LiveGame.stageFinishedBy(value) >= stg)
						{
							stg = LiveGame.stageFinishedBy(value) + 1;
							left = stg <= Rewards.STAGES ? Rewards.STAGE_HITS[stg - 1] : 0;
						}
						break;
					case "stability":
						st = value;
						break;
					case "beastIn":
						beasts.spawned(vars.get(i)[0], value);
						break;
					case "beastOut":
						beasts.despawned(value);
						break;
					case "reload":
						beasts.reloaded();
						break;
					default:
						break;
				}
			}
			beasts.endTick();
			if (e >= 0)
			{
				beast[e] = !npcs ? VentFilter.BEAST_UNKNOWN : beasts.aliveAt(tick) ? VentFilter.BEAST : VentFilter.NO_BEAST;
				ventA[e] = a;
				ventB[e] = b;
				ventC[e] = c;
				chambers[e] = ch;
				stability[e] = st;
				earthquake[e] = quakeTicks.contains(tick);
				points[e] = pts;
				flips[e] = fl;
				stage[e] = stg;
				hitsLeft[e] = left;
			}
		}
	}

	private static int vent(int value)
	{
		return value == 127 ? VentFilter.UNKNOWN : value;
	}

	int vent(int which, int elapsed)
	{
		return which == 0 ? ventA[elapsed] : which == 1 ? ventB[elapsed] : ventC[elapsed];
	}

	/**
	 * Every recorder trace in {@code traces/}, as resource names ("/20261211T023317Z.tsv"), oldest
	 * first: tests that should see every game use this, so a new game cannot be left out.
	 */
	static java.util.List<String> allTraces() throws IOException
	{
		try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.list(java.nio.file.Paths.get("traces")))
		{
			return files.map(f -> f.getFileName().toString()).filter(n -> n.endsWith(".tsv")).sorted()
				.map(n -> "/" + n).collect(java.util.stream.Collectors.toList());
		}
	}

	static RecordedGame load(String resource) throws IOException
	{
		List<int[]> vars = new ArrayList<>();
		List<String> names = new ArrayList<>();
		Set<Integer> quakes = new HashSet<>();
		boolean chat = false;
		try (InputStream in = RecordedGame.class.getResourceAsStream(resource))
		{
			if (in == null)
			{
				throw new IOException("missing test resource " + resource);
			}
			BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
			for (String line; (line = reader.readLine()) != null; )
			{
				if (line.isEmpty() || line.startsWith("#"))
				{
					continue;
				}
				String[] f = line.split("\t");
				if (f.length >= 4 && (f[1].equals("var") || f[1].equals("var0")))
				{
					vars.add(new int[]{Integer.parseInt(f[0]), Integer.parseInt(f[3])});
					names.add(f[2]);
				}
				else if (f.length >= 4 && f[1].equals("chat"))
				{
					chat = true;
					if (f[3].contains(EARTHQUAKE))
					{
						quakes.add(Integer.parseInt(f[0]));
					}
					if (f[3].startsWith("You chip off a part of the boulder") || f[3].startsWith("You mine out one"))
					{
						vars.add(new int[]{Integer.parseInt(f[0]), 1});
						names.add("hit");
					}
				}
				else if (f.length >= 4 && (f[1].equals("npc+") || f[1].equals("npc-")))
				{
					int tick = Integer.parseInt(f[0]);
					int id = Integer.parseInt(f[3]);
					if (!names.contains("npc"))
					{
						vars.add(new int[]{tick, 0});
						names.add("npc"); // the trace records NPCs
					}
					// Floating boulder NPCs 7808, 7810, ... mark a finished stage.
					if (f[1].equals("npc+") && id >= 7808 && id <= 7816 && id % 2 == 0)
					{
						vars.add(new int[]{tick, id});
						names.add("stageDone");
					}
					if (id == LAVA_BEAST)
					{
						vars.add(new int[]{tick, Integer.parseInt(f[2])});
						names.add(f[1].equals("npc+") ? "beastIn" : "beastOut");
					}
				}
				else if (f.length >= 2 && f[1].equals("load"))
				{
					vars.add(new int[]{Integer.parseInt(f[0]), 0});
					names.add("reload");
				}
				else if (f.length == 1)
				{
					// First trace: "242 progress = 2"
					String[] w = line.trim().split(" ");
					if (w.length == 4 && w[2].equals("="))
					{
						vars.add(new int[]{Integer.parseInt(w[0]), Integer.parseInt(w[3])});
						names.add(w[1].equals("progress") ? "phase" : w[1]);
					}
				}
			}
		}
		return new RecordedGame(vars, names, quakes, chat);
	}
}
