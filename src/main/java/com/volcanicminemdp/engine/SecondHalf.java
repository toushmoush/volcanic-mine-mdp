package com.volcanicminemdp.engine;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/**
 * What the second half is worth, by what carries over the 5:00 re-roll: the stability, how far
 * the boulder has got and how many flips are used. First-half plans are scored to the re-roll
 * and then take their value from here, so a plan that arrives at 5:00 with little stability, a
 * slow boulder or its flips spent pays for it.
 *
 * <p>The re-roll forgets the vents (each new one is drawn evenly from 25-75), so nothing else
 * about them carries over. Chamber settings do, but every rule is symmetric about 50, so any
 * setting is right for each new vent half the time; only what fixing them costs differs (no rock
 * to unblock one, a rock to block one). Across all eight settings the second half's value moved
 * by 1.6% at most, so the table is built with every chamber open and ignores them.
 *
 * <p>Each entry is the {@link Planner}'s best plan at 5:00 from that state, holding no points (the
 * points held at 5:00 are added on top), so it is as good as the planner's second half. The table
 * is built offline from a {@link PlayerModel} ({@code ./gradlew buildSecondHalf}) and must be
 * rebuilt when the model, the rules or the planner change; a test recomputes entries to catch a
 * stale table.
 */
final class SecondHalf
{
	static final int[] STABILITY = {10, 20, 30, 40, 50, 60, 70, 80, 90, 100};
	static final int[] HITS_DONE = {0, 15, 30, 45, 60, 75, 90, 105, 120, 135, 150, 165, 180, 195, 210, 225};
	static final int[] FLIPS_USED = {0, 2, 4, 6};
	static final String TRACE_2_TABLE = "second-half-trace2.tsv";

	private static final SecondHalf TRACE_2 = load(TRACE_2_TABLE);

	/** Expected XP and points from 5:00 on, by stability, hits done and flips used. */
	private final double[][][] value;
	private final double[][][] points;

	private SecondHalf(double[][][] value, double[][][] points)
	{
		this.value = value;
		this.points = points;
	}

	/** The table for a player model, or null if none has been built for it. */
	static SecondHalf of(PlayerModel m)
	{
		return m == PlayerModel.TRACE_2 ? TRACE_2 : null;
	}

	static int totalHits()
	{
		int n = 0;
		for (int h : Rewards.STAGE_HITS)
		{
			n += h;
		}
		return n;
	}

	/** Hits done on the boulder at a stage with some hits left in it. */
	static double hitsDone(int stage, double hitsLeft)
	{
		if (stage > Rewards.STAGES)
		{
			return totalHits();
		}
		double done = 0;
		for (int i = 0; i < stage - 1; i++)
		{
			done += Rewards.STAGE_HITS[i];
		}
		return done + Rewards.STAGE_HITS[stage - 1] - hitsLeft;
	}

	/** Where the boulder is after {@code hitsDone} hits: the stage and hits left in it. */
	static int[] boulderAt(int hitsDone)
	{
		int left = hitsDone;
		for (int i = 0; i < Rewards.STAGES; i++)
		{
			if (left < Rewards.STAGE_HITS[i])
			{
				return new int[]{i + 1, Rewards.STAGE_HITS[i] - left};
			}
			left -= Rewards.STAGE_HITS[i];
		}
		return new int[]{Rewards.STAGES + 1, 0};
	}

	/** {expected XP, expected points} from 5:00 on, interpolated; points held at 5:00 not included. */
	double[] at(double stability, double hitsDone, int flipsUsed)
	{
		double[] s = cell(STABILITY, stability);
		double[] h = cell(HITS_DONE, hitsDone);
		double[] f = cell(FLIPS_USED, Math.min(flipsUsed, Rewards.MAX_FLIPS));
		double v = 0;
		double p = 0;
		for (int a = 0; a < 2; a++)
		{
			for (int b = 0; b < 2; b++)
			{
				for (int c = 0; c < 2; c++)
				{
					double w = (a == 0 ? 1 - s[1] : s[1]) * (b == 0 ? 1 - h[1] : h[1]) * (c == 0 ? 1 - f[1] : f[1]);
					int i = (int) s[0] + a;
					int j = (int) h[0] + b;
					int k = (int) f[0] + c;
					if (w > 0)
					{
						v += w * value[i][j][k];
						p += w * points[i][j][k];
					}
				}
			}
		}
		return new double[]{v, p};
	}

	/** {lower index, fraction towards the next}, clamped to the grid. */
	private static double[] cell(int[] grid, double x)
	{
		if (x <= grid[0])
		{
			return new double[]{0, 0};
		}
		for (int i = 0; i + 1 < grid.length; i++)
		{
			if (x <= grid[i + 1])
			{
				return new double[]{i, (x - grid[i]) / (grid[i + 1] - grid[i])};
			}
		}
		return new double[]{grid.length - 2, 1};
	}

	/**
	 * The planner as the table is built with: a quarter of the runs it plans with in play, so a
	 * rebuild takes about a minute and a half, not five. An entry averages a whole second half, so it
	 * can stand more noise than a plan in play.
	 */
	static final Planner.Settings BUILD = Planner.Settings.DEFAULT.withRuns(1_000, 4_000);

	/** The planner's best plan at 5:00 from one grid state, as {expected XP, expected points}. */
	static double[] compute(PlayerModel m, Planner.Settings s, int stability, int hitsDone, int flipsUsed)
	{
		int[] boulder = boulderAt(hitsDone);
		VentFilter belief = VentFilter.afterReroll(VentFilter.Settings.DEFAULT, stability);
		Progress p = new Progress(0, flipsUsed, 0, boulder[0], boulder[1], 0);
		Planner.Option best = Planner.plan(belief, p, m, s).best();
		return new double[]{best.value, best.points};
	}

	/**
	 * Builds every entry, many at once (each is independent and its runs are seeded, so the table
	 * is the same however it is split up), and writes them in grid order.
	 */
	static void build(PlayerModel m, Planner.Settings s, PrintWriter out, Consumer<String> log)
	{
		int n = STABILITY.length * HITS_DONE.length * FLIPS_USED.length;
		double[][] v = new double[n][];
		java.util.concurrent.atomic.AtomicInteger done = new java.util.concurrent.atomic.AtomicInteger();
		java.util.stream.IntStream.range(0, n).parallel().forEach(i ->
		{
			int[] g = grid(i);
			v[i] = compute(m, s, g[0], g[1], g[2]);
			int d = done.incrementAndGet();
			if (d % 40 == 0)
			{
				log.accept(d + " of " + n);
			}
		});
		out.println("# The second half's value from 5:00 by what carries over; built by ./gradlew buildSecondHalf.");
		out.println("stability\thits_done\tflips_used\txp\tpoints");
		for (int i = 0; i < n; i++)
		{
			int[] g = grid(i);
			out.printf("%d\t%d\t%d\t%.3f\t%.3f%n", g[0], g[1], g[2], v[i][0], v[i][1]);
		}
	}

	/** Entry i of the grid in file order: {stability, hits done, flips used}. */
	private static int[] grid(int i)
	{
		int f = i % FLIPS_USED.length;
		int h = i / FLIPS_USED.length % HITS_DONE.length;
		int st = i / (FLIPS_USED.length * HITS_DONE.length);
		return new int[]{STABILITY[st], HITS_DONE[h], FLIPS_USED[f]};
	}

	static SecondHalf load(String resource)
	{
		InputStream in = SecondHalf.class.getResourceAsStream(resource);
		if (in == null)
		{
			return null;
		}
		double[][][] value = new double[STABILITY.length][HITS_DONE.length][FLIPS_USED.length];
		double[][][] points = new double[STABILITY.length][HITS_DONE.length][FLIPS_USED.length];
		int filled = 0;
		try (BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8)))
		{
			String line;
			while ((line = r.readLine()) != null)
			{
				if (line.startsWith("#") || line.startsWith("stability"))
				{
					continue;
				}
				String[] f = line.split("\t");
				int i = indexOf(STABILITY, Integer.parseInt(f[0]));
				int j = indexOf(HITS_DONE, Integer.parseInt(f[1]));
				int k = indexOf(FLIPS_USED, Integer.parseInt(f[2]));
				value[i][j][k] = Double.parseDouble(f[3]);
				points[i][j][k] = Double.parseDouble(f[4]);
				filled++;
			}
		}
		catch (IOException e)
		{
			throw new UncheckedIOException(e);
		}
		if (filled == 0)
		{
			return null; // not built yet: the first half is planned without it
		}
		if (filled != STABILITY.length * HITS_DONE.length * FLIPS_USED.length)
		{
			throw new IllegalStateException(resource + " has " + filled + " entries, not a full grid");
		}
		return new SecondHalf(value, points);
	}

	private static int indexOf(int[] grid, int x)
	{
		for (int i = 0; i < grid.length; i++)
		{
			if (grid[i] == x)
			{
				return i;
			}
		}
		throw new IllegalArgumentException(x + " is not on the grid");
	}
}
