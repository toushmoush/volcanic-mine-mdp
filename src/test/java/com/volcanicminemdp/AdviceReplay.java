package com.volcanicminemdp;

import com.volcanicminemdp.engine.MineRules;
import com.volcanicminemdp.engine.PlayerModel;
import com.volcanicminemdp.engine.Rewards;
import com.volcanicminemdp.engine.LiveGame;
import com.volcanicminemdp.engine.VentFilter;
import java.nio.file.Paths;
import java.util.List;

/**
 * Plays a recorded game through the plugin's own path (LiveGame, then Advice) and prints what the
 * overlay would have shown at each update and after each check or chamber change:
 * {@code ./gradlew replayAdvice -Ptrace=traces/<file>.tsv} (add {@code -Psteps} for whole plans).
 */
public final class AdviceReplay
{
	private AdviceReplay()
	{
	}

	public static void main(String[] args) throws Exception
	{
		boolean steps = args.length > 1 && args[1].equals("steps");
		List<String[]> lines = TracePlayer.read(Paths.get(args[0]));
		LiveGame live = new LiveGame(VentFilter.Settings.DEFAULT, PlayerModel.TRACE_2);
		int li = 0;
		int last = Integer.parseInt(lines.get(lines.size() - 1)[0]);
		int chambers = -1;
		int checked = 0;
		int stage = -1;
		Advice shown = null;
		boolean saidLeave = false;
		for (int tick = Integer.parseInt(lines.get(0)[0]); tick <= last; tick++)
		{
			for (; li < lines.size() && Integer.parseInt(lines.get(li)[0]) == tick; li++)
			{
				TracePlayer.feed(live, lines.get(li));
			}
			live.advanceTo(tick);
			if (!live.tracking())
			{
				continue;
			}
			int e = live.elapsed();
			int ch = live.chambers();
			int ck = 0;
			for (int v = 0; v < 3; v++)
			{
				ck |= live.filter().checked(v) ? 1 << v : 0;
			}
			if (shown != null && !saidLeave && shown.leaveNowAt(e))
			{
				// The overlay turns to LEAVE NOW on its own once the plan's last tick to go comes.
				saidLeave = true;
				System.out.printf("e=%3d %s LEAVE NOW (the plan's last tick to go)%n", e, Advice.clock(e));
			}
			boolean update = e > 0 && e % 25 == 0 && e <= 925;
			boolean open = e <= MineRules.LAST_UPDATE_TICK || live.stage() > Rewards.STAGES;
			if (e >= 1 && e < MineRules.ERUPTION_TICK && open && (update || ch != chambers || ck != checked || live.stage() != stage))
			{
				stage = live.stage();
				chambers = ch;
				checked = ck;
				Advice a = Advice.work(live.snapshot(), ch, shown);
				shown = a;
				saidLeave = a.leaveNow;
				System.out.printf("e=%3d %s stab %3d ch %d stage %d/%2d  risk %3.0f%%  %s%s  [%s %s %s] worth %.0f early %.0f%% rescued %.0f%% %s%n",
					e, Advice.clock(e), live.stability(), ch, live.stage(), live.hitsLeft(), 100 * a.driftRisk,
					a.leaveNow ? "LEAVE NOW " : "", a.next, a.vents[0], a.vents[1], a.vents[2], a.value, 100 * a.early, 100 * a.rescued, a.leaveRule);
				if (steps)
				{
					for (String s : a.steps)
					{
						System.out.println("        " + s);
					}
				}
			}
		}
	}
}
