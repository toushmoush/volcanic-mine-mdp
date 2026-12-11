package com.volcanicminemdp;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import javax.inject.Inject;
import net.runelite.client.ui.overlay.OverlayPanel;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.components.LineComponent;
import net.runelite.client.ui.overlay.components.TitleComponent;

/** Display only: the latest advice, as text. Nothing here reads the game or acts in it. */
class VolcanicMineMdpOverlay extends OverlayPanel
{
	private static final Color MUTED = new Color(190, 190, 190);

	private final VolcanicMineMdpPlugin plugin;
	private final VolcanicMineMdpConfig config;

	@Inject
	VolcanicMineMdpOverlay(VolcanicMineMdpPlugin plugin, VolcanicMineMdpConfig config)
	{
		super(plugin);
		this.plugin = plugin;
		this.config = config;
		setPosition(OverlayPosition.TOP_LEFT);
	}

	@Override
	public Dimension render(Graphics2D graphics)
	{
		if (!config.showAdvice() || !plugin.inGame())
		{
			return null;
		}
		panelComponent.setPreferredSize(new Dimension(280, 0));
		panelComponent.getChildren().add(TitleComponent.builder().text("Volcanic Mine").build());

		if (!plugin.tracking())
		{
			line("Joined mid-game: advice from the next game", MUTED);
			return super.render(graphics);
		}
		Advice a = plugin.advice();
		if (a == null)
		{
			line(plugin.planning() ? "Working it out..." : "Waiting for the first update", MUTED);
			return super.render(graphics);
		}

		panelComponent.getChildren().add(LineComponent.builder()
			.left("Vents A / B / C").right(a.vents[0] + " / " + a.vents[1] + " / " + a.vents[2]).build());
		panelComponent.getChildren().add(LineComponent.builder()
			.left(String.format("If nothing changes, below 10 by %s", a.firstHalf ? "5:00" : "the end"))
			.right(String.format("%.0f%%", 100 * a.driftRisk))
			.rightColor(a.driftRisk >= 0.1 ? Color.ORANGE : Color.WHITE).build());

		if (a.leaveNow)
		{
			line("LEAVE NOW", Color.RED);
		}
		else
		{
			for (String s : a.steps)
			{
				line(s, Color.WHITE);
			}
			panelComponent.getChildren().add(LineComponent.builder()
				.left("Expected from here").right(String.format("%,.0f XP", a.value)).build());
			if (a.early > 0 || a.rescued > 0)
			{
				line(String.format("Fixes on the way in %.0f%%, leaves early in %.0f%%", 100 * a.rescued, 100 * a.early), MUTED);
				line(a.leaveRule, MUTED);
			}
		}
		line(String.format("as of %s%s", Advice.clock(a.elapsed), plugin.planning() ? ", updating" : ""), MUTED);
		return super.render(graphics);
	}

	private void line(String text, Color color)
	{
		panelComponent.getChildren().add(LineComponent.builder().left(text).leftColor(color).build());
	}
}
