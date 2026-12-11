package com.volcanicminemdp;

import static org.junit.Assert.assertEquals;

import java.time.Instant;
import org.junit.Test;

public class TraceTest
{
	private static final Instant START = Instant.parse("2026-12-11T01:47:51Z");

	@Test
	public void writesHeaderThenOneTabSeparatedLinePerEvent()
	{
		Trace trace = new Trace(START);
		trace.add(242, "var", "phase", 2);
		trace.add(285, "chat", "GAMEMESSAGE", "line\tone\nline two");

		assertEquals("#volcanic-mine-mdp trace\tformat 1\n"
			+ "#started\t2026-12-11T01:47:51Z\n"
			+ "242\tvar\tphase\t2\n"
			+ "285\tchat\tGAMEMESSAGE\tline one line two\n", trace.text());
	}

	@Test
	public void fileNameIsUtcAndSafeOnWindows()
	{
		assertEquals("20261211T014751Z.tsv", new Trace(START).fileName());
	}
}
