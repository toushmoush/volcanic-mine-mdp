package com.volcanicminemdp;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;

/**
 * An in-memory record of one Volcanic Mine game, written out as tab-separated lines of
 * {@code tick, kind, fields...}. Kept free of client types so it can be unit-tested.
 */
final class Trace
{
	static final int FORMAT_VERSION = 1;

	private static final DateTimeFormatter FILE_NAME =
		DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC);

	private final Instant started;
	private final StringBuilder text = new StringBuilder();

	Trace(Instant started)
	{
		this.started = started;
		text.append("#volcanic-mine-mdp trace\tformat ").append(FORMAT_VERSION).append('\n');
		text.append("#started\t").append(started).append('\n');
	}

	void add(int tick, String kind, Object... fields)
	{
		text.append(tick).append('\t').append(kind);
		for (Object field : fields)
		{
			text.append('\t').append(clean(String.valueOf(field)));
		}
		text.append('\n');
	}

	String fileName()
	{
		return FILE_NAME.format(started) + ".tsv";
	}

	String text()
	{
		return text.toString();
	}

	/** Chat text can contain anything; keep each event on one line with a fixed field count. */
	static String clean(String s)
	{
		return s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
	}
}
