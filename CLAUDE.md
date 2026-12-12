@AGENTS.md

# Project notes: Volcanic Mine Solo

AGENTS.md above is RuneLite's upstream template guidance. Its rules apply.

These notes describe the model as it stands. How it got here, and why each change was made, is in
the commit messages (`git log`); keep it there, not here.

## Goal

A RuneLite Plugin Hub plugin for **solo** Volcanic Mine (OSRS):
1. A continuously updated probability of collapse, or of stability dropping below a threshold.
2. Advice that maximizes expected XP per hour: when to fix which vent, whether to check a vent,
   when to use the 300-point flip budget, and whether to leave early.

This plugin is deliberately separate from Ultimate Volcanic Mine (UVM); do not propose
contributing to UVM instead.

Never add menu entries, inject input, or automate anything. Advice is display-only.

## Build, test and tools

- `./gradlew build`: compiles and runs every test. Java 11.
- `./gradlew buildSecondHalf` (about 2 min): rebuilds the second-half table in
  `src/main/resources`. **Rebuild after changing the model, rules or planner**; `SecondHalfTest`
  recomputes two entries and fails on a stale table.
- `./gradlew replayAdvice -Ptrace=traces/<file>.tsv` (add `-Psteps` for whole plans): what the
  overlay would have shown through a recorded game, through the plugin's own path.
- `./gradlew rankPlans -Ptrace=traces/<file>.tsv -Pat=<elapsed tick> [-Ptop=<n>]`: the best plans
  at one moment of a recorded game, with values, early-leave share, risk and worded steps. Use it
  to ask why the planner chose something, rather than writing a throwaway test.
- `./gradlew plannerSnapshot`: the planner's numbers at the start and at 5:00 of every recorded
  game, written to `snapshots/planner.tsv`. Commit it with the change that moved it.
- `./gradlew run`: a dev client with the plugin loaded.

Tests hold invariants only: the simulator reproduces every trace, the filter is never
contradicted by any recorded game, `LiveGame` matches the replay, plans keep within the death
limit, re-scored values hold up on fresh runs, the wording. How good the advice is (values, how
often plans leave early) moves whenever the model improves, so it is tracked in the snapshot, not
asserted.

## Traces

Recorded games live in `traces/` and are on the test classpath; every test that replays games
reads all of `traces/*.tsv` (`RecordedGame.allTraces()`). The recorder (setting "Record games",
off by default) writes each game as TSV to `~/.runelite/plugin-data/volcanic-mine-mdp/traces/`;
copy new ones into `traces/`. Hub plugins must do file I/O through
`net.runelite.client.util.Filepath`, never `java.io`.

Lines are `tick kind ...`: varbit changes (`var`), game messages (`chat`), NPC spawns (`npc+`),
position, XP drops. Format 2 adds `meta mining <level> <boosted>` and one
`meta pickaxe <worn|inventory> <itemId> <name>` line per pickaxe at the start. Only game, spam,
message-box and engine chat lines are recorded; check new traces for player chat before
committing them. `traces/2026-12-10-solo-1.txt` predates the recorder (`tick name = value`).

All traces so far: 89 Mining, dragon pickaxe, prospector outfit.

## Mechanics

None of this is official: reverse-engineered by UVM (`rtaylor4444/UltimateVolcanicMine`) and
`masterByro/volcanicMine`, then checked against our traces. **Confirmed** means it fits every
trace so far, not that it is proven.

**Timing**
- Tick = 0.6 s. T0 is the tick the phase varbit goes 1→2; elapsed time e counts from it. The game
  lasts 1000 ticks; the overlay shows time left as (1000 − e) × 0.6 s, as the game's timer does.
- Vents move at T0+10k; stability updates at T0+25k. **Confirmed.** Re-roll at 500 (5:00), last
  update 925, eruption 950 (0:30: stability set to 5, no mining or fixing after), end 1000.
- `FOSSIL_MINE_TIME_REMAINING` is ticks remaining, seen by the client only every 6 ticks.
  `FOSSIL_MINE_PROGRESS_STATUS` is the **game phase**: 1 lobby, 2 game, 3 from the eruption, 0
  after leaving. Boulder HP is not a varbit.

**Vents**
- Drift: up if the chamber is blocked, down if open, 2 per move, 1 inside 41–59. B moves 1 less
  while A is in 41–59; C 1 less for each of A and B in 41–59. Updated in order C, B, A, each
  seeing the others' pre-move values. Clamped 0–100. **Confirmed.**
- Chamber bits A=1, B=2, C=4; set = blocked. A change applies from the next move (a change on a
  move tick applies to that move). **Confirmed.** One or more chambers are blocked at T0; after
  that only the player changes them: unblock by mining it ("You manage to clear the blockage."),
  block with a large rock from a rock pile. Each change is a flip (50 points, at most 6). One rock
  serves any number of flips: clearing the blockage gives it back.
- Unchecked vents read 127. Checked vents stay shown for the rest of the half. Vents start in
  30–70 and re-roll in 25–75 at 5:00 (the stated ranges, used as priors; a game that conflicts
  would show as a filter reset, and none has).
- **Events:** a 15-tick cycle at T0+15k+10. An event on a cycle tick replaces that tick's vent move
  and stability update, if it has them. Earthquakes ("A sudden earthquake strikes the cavern!")
  are events; some events show no message. **Confirmed** by exact replay.

**Stability**
- Change = −25 + Σ s(v), s(v) = ceil(16·(50−|50−v|)/50), on post-move vent values. Starts at 50,
  capped at 100. **Confirmed.**
- **+1 when no lava beast is alive** at the update (NPC 7817, `MineRules.NO_BEAST_BONUS`). On an
  update tick a beast spawning then does not count yet and one despawning then no longer does; a
  despawn on a scene-reload tick is not a death (`LavaBeasts`). With it, the filter with no
  allowance for misfits resets once in 20 games, against 39-43 with the beasts' times shifted 30
  ticks and 21 for the earlier "+1 at the first update only". The first beast spawns at elapsed
  24-62, so the first update usually has the +1; later about 6% do. Forward runs draw it
  (`MineRules.noBeastChance`). Still unexplained: three +1s in one half of `20261211T232104Z`, so
  the filter allows 1 off either way now and then (`VentFilter.OFF_BY_ONE`, 0.01).
- The 5:00 update uses pre-re-roll vents. Collapse at stability ≤ 0 is assumed, not observed.

**Boulder and rewards**
- Five stages of 41/41/41/41/61 hits; every hit removes 1 HP with one XP drop and one message
  ("You chip off a part of the boulder." or "You mine out one <ore> ore fragment."). Between
  stages it floats for 8–23 ticks. Floating boulder NPCs 7808, 7810, ... 7816 mark stages 1–5
  done; a boulder can despawn and respawn, so the NPC id names the stage, never a count.
- Points: +1 per chip, +50 per flip while any of the 6 remain, +50 per check of an unchecked
  vent. Fragments pay by ore (gold 34, mithril 44, adamantite 55, runite 70, coal 25); finishing
  stage 5 pays 100. Fragment chance per hit by stage: 1/20, 1/12, 1/8, 1/5, 1/3, so a tick of
  mining is worth about 8 XP at stage 1 and 37 at stage 5, and stage 5 is near half a game.
- XP: chip 5, fragments 40/60/100/150 (gold to runite), ×1.025 with the prospector outfit.
  Points convert at 3.8 XP each (3.895 with the outfit) after leaving by the rope.
- Dying, by collapse or by staying past 0:00, loses the points; mining XP already earned is kept.

**Layout** (x/y on plane 1; north up)
- The solo boulder is in the middle lane on x=3808: stage 1 y=10129, 2 10137, 3 10151, 4 10173,
  5 about 10201.
- Each vent has a south check point level with stages 1–2 and a north one level with stages 4–5.
  Chambers and rock piles sit mid-map level with stages 3–4: A west (3786, 10155), B beside the
  lane next to stage 4's spot (3814, 10170–10174), C east (about 3826, 10158). Stairs mid-map
  level with stage 3; out means up the stairs and to the rope, about 20 ticks more.
- Routes cross lava by stepping stones, water throws and jumps, so trip times are measured, not
  derived from distance.

## The engine (`com.volcanicminemdp.engine`, no client dependencies)

- `MineRules` (constants and per-tick rules), `MineState`, `Simulator.step`: exact and
  deterministic; the caller supplies chamber changes, events and re-roll values.
  `TraceReplayTest` reproduces every logged vent value and stability update.
- `VentFilter`: exact discrete Bayesian filter over (A, B, C) in 0–100, dense 101³ grid, branching
  on a silent event where one could matter (probability in `Settings.DEFAULT`). If observations
  rule out everything it resets to what the view allows and counts it; `FilterReplayTest`
  requires zero resets on every recorded game, replayed up to when the player left.
- `Risk`: runs the filter's combinations forward under a `ChamberPlan`, sampling events (and the
  belief, past 20,000 runs) with a fixed seed so plans compare on the same draws. Forward event
  rate 9/78 per cycle tick with a move or update. The horizon stops at the end of the half.
- `PlayerModel` (chosen once, in the plugin: `PlayerModel.TRACE_2`): 3.15 ticks a hit (the mean in
  play), 25-tick stage transitions, exit times by stage (`exitTicks`, plus a 10-tick margin), and
  the trip menu (`TripOption`: from the start, out from stage k and back, instead of the walk from
  stage k to k + 1, and exits). Times are measured from traces where they can be, otherwise
  masterByro's hand-written notes (`UvmTimes`); each option's name says which.
- `Timeline` turns a plan into ticks. A mid-stage trip pushes all later mining back; a trip on a
  stage change costs only its extra over the direct walk. A plan leaves once the boulder is done,
  or at the last stage it finished if that is worth more than walking on, or else at the latest
  feasible tick. `Timeline.steps` gives the plan's trips in the order they are made, with each
  stop's tick and whether its fix is made only if needed.
- `Planner.plan(belief, Progress, PlayerModel, Settings)`: receding horizon. Scores stay, one or
  two trips, check plans and leaving now, recommends the best, and is run again as the game moves.
  `Scoring` scores a plan on the runs; `CheckPlans` builds check plans.

**What a plan is worth**: XP mined until leaving, plus 3.8 × bonus per point held when out
(surviving runs only), plus 11 XP per tick out before 0:00 (`Settings.xpPerTickSaved`: leaving
early starts the next game sooner, about 12,000 XP a game). A collapse gets nothing for points or
time.

**Rules the planner keeps**
- **Death is a hard limit, not a cost**: a plan may stay only while P(stability below 5 by the time
  the player is out) is at most 1% (`Settings.DEFAULT`).
- **Every plan leaves by a rule, not a time** (`LeaveRule`): at each update the player is not
  mid-trip, project stability over the updates before they could be out, from the latest change
  and optionally its trend, and leave if the low is within a margin of the floor. Each plan gets
  the boldest margin that keeps it within the limit. Plans safe without leaving never leave.
- **Fix before leaving** (`LeaveRule.rescueMargin`): a second, higher margin sets off a rescue,
  checking B and C unless known and fixing the ones that need it (timings by stage, `RESCUE`).
- **A fix after a check is made only if needed**: per run, only if it drives the vent towards 50,
  and not when the vent reads 40–60 (`ChamberPlan.NEAR_HALF`); a skipped fix gives its time back
  (`PlayerModel.fixSaving`). The player decides at the vent from the reading.
- **No blind changes**: a chamber may change only if its vent was checked this half or the
  filter is 90% sure of its side of 50 (`SURE`); a block and unblock within one move is allowed.
- **No stop past the end of the current half.**
- On the opening walk (before the first chip) trips out from stage 1 set off once every start
  trip the player could be on is over: where they are on the walk is not known.
- **Checks are planned for what they reveal** (`CheckPlans.checkThenDecide`): runs are grouped by
  the readings (bins of 5) and each group gets its own best way on. This is optimistic on the
  same runs, so `PlannerReplayTest` re-scores check plans and leave rules on fresh runs and
  requires the value within 3%.
- **The first half sees the second** (`SecondHalf`): first-half runs still in at 5:00 take the
  second half's value from a table (stability × hits done × flips used, chambers open: they do not
  matter at the re-roll), built from the planner's own best plans.

## The plugin (`com.volcanicminemdp`)

- `VolcanicMineMdpPlugin` feeds `LiveGame` what the client shows (varbits, chips and earthquakes
  from game messages, floating-boulder and lava-beast NPCs, scene reloads) and steps it one tick
  behind. It re-plans on its own thread at every stability update, check, chamber change and stage change (after the last update,
  only once the boulder is done); results for a previous game are dropped.
- `Advice` words the plan from each trip's stops (`Advice.describe`), not from trip names:
  "start: check A, unblock A if over 60, check B", "when stage 4 is done: flip B (x4)",
  "block B (for points) and return, go at 4:10 left". No "rock"; known vents are not checked
  again. Once the boulder is done: "Boulder done: head out".
- The advice keeps to the plan shown while it is within 150 XP of the best, and prefers mining on
  to a trip worth no more than that (`Planner.Recommendation.choose`): differences that small are
  noise, and a change of advice costs the player reading and walking.
- Every advice carries the plan's last tick to stop mining and still be out (`Planner.deadline`,
  margin included). From 1:30 before it, "keep mining" says when; once it comes the overlay shows
  LEAVE NOW by itself, as nothing is re-planned after the last update until the boulder is done.
- `VolcanicMineMdpOverlay` shows the vents, "Collapse risk" (below the floor by the end of the
  half if nothing changes) and the next step, or LEAVE NOW; "Show plan details" adds the whole
  plan, the expected value and the leave rule.
- A game joined mid-way is not followed (the filter needs every update).

## Known gaps, most important first

1. A check plan decides once after its check; what follows is scored as if nothing more were
   learnt from checks (updates are still read, by the leave rule).
2. Exit times from stages 2 and 3 are estimates; exits with checks from stages 1–4 are built from
   stage 5's.
3. Many trip times are one other player's estimates; they should become sums of measured legs.
4. Rescue timings for stages 1, 2 and 5 are borrowed from stages 3 and 4, and a rescue is assumed
   to fix perfectly.
5. On the opening walk, the plan without a start trip mines from now as if at the boulder, so it
   competes with start trips on easy terms; trips from stage 1 are timed from the end of the
   longest opening, which may be late.
6. Timings still wanted: fixing chamber C, leaving via north B and C, south C from stage 3.

## Policy notes (checked 2026-12-10)

- RuneLite's rejected list includes "Volcanic Mine Helper: removed at Jagex's request" (2018,
  release 1.2.13): platform timers, a lava-beast prayer overlay, and stability, timer and platform
  notifiers. The closest current analogue is the Hallowed Sepulchre trap predictor, also removed
  at Jagex's request.
- UVM's Plugin Hub build at commit 77bcfe9 (2026-11-04) includes its collapse predictor and solo
  guide.
