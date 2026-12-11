package com.volcanicminemdp.engine;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;

/** Builds the second-half table for the user's player model: {@code ./gradlew buildSecondHalf}. */
public final class SecondHalfBuilder
{
	private SecondHalfBuilder()
	{
	}

	public static void main(String[] args) throws IOException
	{
		Path out = Paths.get(args[0]);
		Files.createDirectories(out.getParent());
		// Written beside the table and moved over it only when complete, so an interrupted build
		// leaves the old table in place.
		Path partial = out.resolveSibling(out.getFileName() + ".partial");
		long t0 = System.nanoTime();
		try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(partial, StandardCharsets.UTF_8)))
		{
			SecondHalf.build(PlayerModel.TRACE_2, Planner.Settings.DEFAULT, w,
				line -> System.out.printf("%4.0f s  %s%n", (System.nanoTime() - t0) / 1e9, line));
		}
		Files.move(partial, out, StandardCopyOption.REPLACE_EXISTING);
	}
}
