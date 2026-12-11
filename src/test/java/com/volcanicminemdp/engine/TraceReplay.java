package com.volcanicminemdp.engine;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Replays a recorded trace through the {@link Simulator}. Whenever all three vents are known from
 * the log, the simulator is synced to the logged state and stepped forward, and every later logged
 * vent value and stability update is compared with it. An event is assumed on an event tick only
 * when the plain update would contradict the log. Stability that does not change is not logged,
 * so the last logged value stands in for it. Reads both the recorder's TSV and the older
 * "tick name = value" format of the first trace.
 */
final class TraceReplay
{
	private static final String[] VENTS = {"ventA", "ventB", "ventC"};

	/** Varbit events by tick, in log order within a tick. */
	private final TreeMap<Integer, List<String[]>> events = new TreeMap<>();
	/** Inferred values, used only to start the simulator at their tick, never as observations. */
	private final Map<Integer, Map<String, Integer>> assumed = new HashMap<>();

	/** Elapsed ticks where an event had to be assumed to match the log. */
	final List<Integer> eventTicks = new ArrayList<>();
	final List<String> mismatches = new ArrayList<>();
	int ventComparisons;
	int stabilityComparisons;
	int t0 = -1;

	static TraceReplay load(String resource) throws IOException
	{
		TraceReplay replay = new TraceReplay();
		try (InputStream in = TraceReplay.class.getResourceAsStream(resource))
		{
			if (in == null)
			{
				throw new IOException("missing test resource " + resource);
			}
			BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
			for (String line; (line = reader.readLine()) != null; )
			{
				replay.parse(line);
			}
		}
		return replay;
	}

	private void parse(String line)
	{
		if (line.isEmpty() || line.startsWith("#"))
		{
			return;
		}
		String[] f = line.split("\t");
		if (f.length >= 4 && (f[1].equals("var") || f[1].equals("var0")))
		{
			add(Integer.parseInt(f[0]), f[2], Integer.parseInt(f[3]));
		}
		else if (f.length == 1)
		{
			// First trace: "242 progress = 2"
			String[] w = line.trim().split(" ");
			if (w.length == 4 && w[2].equals("="))
			{
				add(Integer.parseInt(w[0]), w[1].equals("progress") ? "phase" : w[1], Integer.parseInt(w[3]));
			}
		}
	}

	/** A value that was not logged but inferred elsewhere, e.g. a vent pinned by stability. */
	TraceReplay assume(int tick, String name, int value)
	{
		assumed.computeIfAbsent(tick, k -> new HashMap<>()).put(name, value);
		events.computeIfAbsent(tick, k -> new ArrayList<>());
		return this;
	}

	private void add(int tick, String name, int value)
	{
		events.computeIfAbsent(tick, k -> new ArrayList<>()).add(new String[]{name, Integer.toString(value)});
	}

	TraceReplay run()
	{
		Map<String, Integer> logged = new HashMap<>();
		for (String vent : VENTS)
		{
			logged.put(vent, -1);
		}
		logged.put("chamberStatus", 0);
		logged.put("stability", 0);

		MineState sim = null;
		for (Map.Entry<Integer, List<String[]>> entry : events.entrySet())
		{
			int tick = entry.getKey();
			int previousTick = events.lowerKey(tick) == null ? tick : events.lowerKey(tick);
			// Step the simulator through the quiet ticks up to this one, then compare.
			if (sim != null)
			{
				for (int t = previousTick + 1; t < tick && t - t0 <= MineRules.ERUPTION_TICK && sim != null; t++)
				{
					sim = advance(sim, t - t0, logged);
				}
			}
			for (String[] e : entry.getValue())
			{
				int value = Integer.parseInt(e[1]);
				if (e[0].equals("phase") && value == 2 && t0 < 0)
				{
					t0 = tick;
				}
				if (isVent(e[0]))
				{
					value = value == 127 ? -1 : value;
				}
				logged.put(e[0], value);
			}
			if (t0 < 0 || tick <= t0)
			{
				continue;
			}
			int elapsed = tick - t0;
			if (elapsed > MineRules.ERUPTION_TICK)
			{
				break;
			}
			if (sim != null)
			{
				sim = advance(sim, elapsed, logged);
			}
			Map<String, Integer> seed = new HashMap<>(logged);
			seed.putAll(assumed.getOrDefault(tick, Collections.emptyMap()));
			if (sim == null && elapsed != MineRules.REROLL_TICK && allVentsKnown(seed))
			{
				sim = new MineState(elapsed, seed.get("ventA"), seed.get("ventB"), seed.get("ventC"),
					seed.get("chamberStatus"), seed.get("stability"));
			}
		}
		return this;
	}

	/** Steps the simulator onto {@code elapsed} and checks it against the log. Null when unsynced. */
	private MineState advance(MineState sim, int elapsed, Map<String, Integer> logged)
	{
		MineState from = sim.withChambers(logged.get("chamberStatus"));
		MineState next = Simulator.step(from, false);
		if (MineRules.isEventTick(elapsed) && !matches(next, elapsed, logged))
		{
			MineState withEvent = Simulator.step(from, true);
			if (matches(withEvent, elapsed, logged))
			{
				next = withEvent;
				eventTicks.add(elapsed);
			}
		}
		if (elapsed != MineRules.REROLL_TICK)
		{
			for (String vent : VENTS)
			{
				int seen = logged.get(vent);
				if (seen >= 0)
				{
					ventComparisons++;
					if (seen != ventValue(next, vent))
					{
						mismatches.add("t" + elapsed + " " + vent + " logged " + seen + " simulated " + ventValue(next, vent));
					}
				}
			}
		}
		if (MineRules.isUpdateTick(elapsed) || elapsed == MineRules.ERUPTION_TICK)
		{
			stabilityComparisons++;
			if (logged.get("stability") != next.stability())
			{
				mismatches.add("t" + elapsed + " stability logged " + logged.get("stability")
					+ " simulated " + next.stability());
			}
		}
		// The re-roll values are unknown until each vent is checked again: resync later.
		return elapsed == MineRules.REROLL_TICK ? null : next;
	}

	private static boolean matches(MineState s, int elapsed, Map<String, Integer> logged)
	{
		boolean checksStability = MineRules.isUpdateTick(elapsed) || elapsed == MineRules.ERUPTION_TICK;
		return ventsMatch(s, logged) && (!checksStability || logged.get("stability") == s.stability());
	}

	private static boolean ventsMatch(MineState s, Map<String, Integer> logged)
	{
		for (String vent : VENTS)
		{
			int seen = logged.get(vent);
			if (seen >= 0 && seen != ventValue(s, vent))
			{
				return false;
			}
		}
		return true;
	}

	private static boolean allVentsKnown(Map<String, Integer> logged)
	{
		for (String vent : VENTS)
		{
			if (logged.get(vent) < 0)
			{
				return false;
			}
		}
		return true;
	}

	private static boolean isVent(String name)
	{
		return name.equals("ventA") || name.equals("ventB") || name.equals("ventC");
	}

	private static int ventValue(MineState s, String vent)
	{
		switch (vent)
		{
			case "ventA":
				return s.ventA();
			case "ventB":
				return s.ventB();
			default:
				return s.ventC();
		}
	}
}
