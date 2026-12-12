package com.volcanicminemdp;

import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import javax.inject.Inject;
import net.runelite.client.ui.overlay.OverlayPanel;
import net.runelite.client.ui.overlay.OverlayPosition;
import net.runelite.client.ui.overlay.components.LineComponent;

/**
 * Display only: the latest advice, as text. By default the vents, the risk if nothing changes and
 * the next step; the whole plan with its numbers if details are on.
 */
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
		panelComponent.setPreferredSize(new Dimension(config.showDetails() ? 260 : 190, 0));

		if (plugin.waiting())
		{
			line("Waiting for the game to start", MUTED);
			return super.render(graphics);
		}
		if (!plugin.tracking())
		{
			// The vent filter needs every update from the start, so a game already under way when
			// the plugin started cannot be followed.
			line("Game already under way:", MUTED);
			line("advice starts next game", MUTED);
			return super.render(graphics);
		}
		Advice a = plugin.advice();
		if (a == null)
		{
			line(plugin.planning() ? "Working it out..." : "Waiting for the game", MUTED);
			return super.render(graphics);
		}

		panelComponent.getChildren().add(LineComponent.builder()
			.left("A " + a.vents[0] + "  B " + a.vents[1] + "  C " + a.vents[2]).build());
		panelComponent.getChildren().add(LineComponent.builder()
			.left("Collapse risk")
			.right(String.format("%.0f%%", 100 * a.driftRisk))
			.rightColor(a.driftRisk >= 0.1 ? Color.ORANGE : Color.WHITE).build());

		// Also once the plan's last tick to go has come: after the last update nothing is re-planned.
		if (a.leaveNowAt(plugin.elapsed()))
		{
			line("LEAVE NOW", Color.RED);
		}
		else if (!config.showDetails())
		{
			line(a.next, Color.WHITE);
		}
		else
		{
			for (String s : a.steps)
			{
				line(s, Color.WHITE);
			}
			panelComponent.getChildren().add(LineComponent.builder()
				.left("Worth from here").right(String.format("%,.0f XP", a.value)).build());
			if (a.early > 0 || a.rescued > 0)
			{
				line(String.format("Fixes on the way in %.0f%%, leaves early in %.0f%%", 100 * a.rescued, 100 * a.early), MUTED);
				line(a.leaveRule, MUTED);
			}
			line(String.format("as of %s%s", Advice.clock(a.elapsed), plugin.planning() ? ", updating" : ""), MUTED);
		}
		return super.render(graphics);
	}

	private void line(String text, Color color)
	{
		panelComponent.getChildren().add(LineComponent.builder().left(text).leftColor(color).build());
	}
}
