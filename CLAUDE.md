@AGENTS.md

# Project notes: Volcanic Mine Solo

AGENTS.md above is RuneLite's upstream template guidance. Its rules apply.

## Goal

A RuneLite Plugin Hub plugin for **solo** Volcanic Mine (OSRS):
1. A continuously updated probability of collapse, or of stability dropping below a threshold.
2. Advice that maximizes expected XP per hour (optionally points): when to fix which vent, whether to
   check a vent, when to use the 300-point cap budget, and whether to leave early.

This plugin is deliberately separate from Ultimate Volcanic Mine (UVM); do not
propose contributing to UVM instead.

## Working model of the mechanics

None of this is official. It was reverse-engineered by UVM (`rtaylor4444/UltimateVolcanicMine`) and
`masterByro/volcanicMine`, then checked against our own traces in `traces/`. Items marked
**confirmed** fit every observation in those traces; everything else is still a hypothesis.

Evidence so far: two solo games. "Confirmed" means "no counterexample yet", not proven.
- `traces/2026-12-10-solo-1.txt`: varbit changes only, one vent unknown in each half; fitted by
  `traces/check_2026-12-10-solo-1.py`.
- `traces/20261211T023317Z.tsv`: full recorder trace, all three vents known for most of both
  halves; checked by `traces/check_trace.py` (uses logged values only, no inference).
That first file predates the recorder: it is `tick name = value` lines and calls the phase varbit
`progress`. The recorder (setting "Record games", off by default) writes later games as TSV to
`~/.runelite/plugin-data/volcanic-mine-mdp/traces/`; copy them into `traces/` to keep them.
Trace format 2 (from 2026-12-11) adds `meta mining <level> <boosted>` and one
`meta pickaxe <worn|inventory> <itemId> <name>` line per pickaxe at the start, and level and
boosted level on every `xp` line. Format 1 traces (`20261211T023317Z.tsv`) lack these; they were
recorded at 89 Mining with a dragon pickaxe.

**Timing**
- Tick = 0.6 s. Let T0 be the tick the phase varbit goes 1→2. Vents move at T0+10k; stability
  updates at T0+25k (first at T0+25). **Confirmed.** Gaps between updates alternate 2 and 3 moves.
- The game lasts 1000 ticks. `FOSSIL_MINE_TIME_REMAINING` is ticks remaining (1000 at T0), but the
  client only sees it change every 6 ticks. In the lobby it counts down from 50.
- `FOSSIL_MINE_PROGRESS_STATUS` is the **game phase**, not boulder progress: 1 lobby, 2 game,
  3 from the 0:30 eruption (T0+950), 0 after leaving. Boulder HP is not exposed as a varbit.

**Vents**
- Drift: up if the chamber is blocked, down if unblocked, 2 per move, 1 inside 41–59. B moves 1 less
  while A is in 41–59; C moves 1 less for each of A and B in 41–59, so 0 when both are. Updated in
  order C, B, A, each seeing the others' pre-move values. Clamped 0–100. **Confirmed**, including
  B frozen for 15 moves and C frozen while both A and B were in band.
- Chamber status bits: A=1, B=2, C=4; set = blocked. A change applies from the next move (a change
  on a move tick applies to that move). **Confirmed.**
- **Events (confirmed by exact replay of both traces):** there is a 15-tick event cycle at
  T0+15k+10. When an event fires on a cycle tick, it replaces that tick's vent move and its
  stability update, if the tick has them; vents and stability simply stay put. Earthquakes
  ("A sudden earthquake strikes the cavern!") are events: in trace 2 all three earthquakes that
  landed on a move or update tick (elapsed 190, 325, 820) skipped it. Some events show no message:
  trace 2 has silent ones at 250 (skipping both a move and an update) and 310; trace 1 has events
  at 130, 340, 370 and 460 (no chat recorded). Silent events had no lava beast spawn, notable
  object change or position difference. The user recalls reading that earthquakes on a vent-update
  tick skip the update (source not found).
- Cycle ticks that are move ticks: T0+30k+10. Cycle ticks that are update ticks: T0+75k+25. Note
  that unchanged stability is not logged (no varbit change), so a skipped update is only visible
  as a missing change; `check_trace.py` compares logged changes only and misses these.
- A skipped move or update shifts the state for the rest of the half, which would explain the
  "ε" seen in UVM's logs: a ±1 error that persists within a game.
- The first chamber is already blocked at T0 (A in trace 1, B in trace 2).
- Unchecked vents read 127. Vents start in 30–70 (assumed) and re-roll at the 5:00 mark (T0+500).
  The assumed solo re-roll range 25–75 is doubtful: the first trace's second half fits only if A
  re-rolled to 25 or below.

**Stability**
- Change = −25 + Σ s(v), s(v) = ceil(16·(50−|50−v|)/50), using post-move vent values on ticks that
  are also move ticks. Starts at 50; capped at 100, and the cap is real (the internal value does
  not exceed it). **Confirmed** with no ±1 term: all 15 uncapped updates of trace 1 (one vent
  inferred) and all 18 updates of trace 2 where every vent was known.
- **The first update (elapsed 25) is 1 higher than the formula** in both games (+13 vs +12, +18
  vs +17); every later update fits exactly. Found when the filter, run from the very start, was
  contradicted early in both games; the exact replays had started later and missed it. Equally
  consistent: stability starts at 51 internally while showing 50. Elapsed 25 is an event tick, so a
  game where an event cancels the first update will tell the two apart (the +1 would then either
  vanish or carry over to elapsed 50). Modelled as `MineRules.FIRST_UPDATE_BONUS`.
- The 5:00 update uses the pre-re-roll vent values. At 0:30 stability is set to 5.
- History: UVM assumes ε ∈ {0,+1} for solo and masterByro alternates 0/1; UVM's 2023–24 solo logs
  fit exactly on 11 of 17 updates. masterByro's ceil(d/3) per vent is ruled out.

**Boulder and rewards**
- Boulder: stages of 41/41/41/41/61 HP. The first four are **confirmed** at exactly 41 hits each
  in trace 2; the fifth (61) was not reached. In solo every successful hit removes 1 HP and gives
  one mining XP drop and one chat message: "You chip off a part of the boulder." or, instead of
  that, "You mine out one <ore> ore fragment."
- Boulder stage changes show as NPCs 7807–7816 (`FOSSIL_MINING_BOULDER_*_BREAKING` then
  `_FLOATING`) and objects 31034–31038. Between stages the boulder floats for 8–23 ticks before
  it can be mined again.
- Points (`FOSSIL_MINE_TEMP_PTS`): +1 per hit; +50 per cap flip (at most 6, 300 points); +50 per
  vent check. Fragment hits pay by ore instead: gold +34, mithril +44, adamantite +55, runite +70.
  Trace 1 also has one +25 that is not yet attributed. No +100 boulder bonus has been seen; neither
  game finished the fifth stage.
- The 0–1 damage hitsplats in trace 2 are lava beast attacks against Protect from Missiles. That
  they often land on T0+30k+10 ticks is a coincidence of attack timing, not a mine mechanic.

**Player setup**
- The plugin is for the user's own use. Traces so far: 89 Mining, dragon pickaxe. Optimal decisions
  depend on setup, so the planner should take hit rate, unblock time and travel legs as measured
  parameters rather than constants; no need to model other setups up front.
- Measured (trace 2, last boulder stage, uninterrupted): 41 hits in 113 ticks, gaps of 3 ticks ×27,
  2 ×11, 5 ×2. Nearly every swing lands, so the hit rate is set by pickaxe speed, not level.

**Travel times**
- masterByro's `times.txt` (Sept–Oct 2026, so the current layout) is hand-written notes: tick
  estimates and averages ("unblock 3.44t avg (2.75/0.8)", suggesting unblocking can fail),
  no method recorded, and some arithmetic slips. Use it as a prior only.
- Unblocking is a mining action: "You swing your pick at the rock." then "You manage to clear the
  blockage." when it succeeds. The chamber varbit changes the next tick. All three unblocks in
  trace 2 took 1–2 ticks from swing to success, i.e. first try. The user has seen unblocks take
  several swings; measure the distribution from traces (the swing message also starts boulder
  mining, so pair it with the clear message).
- The user's routes in the traces are not optimized, so measured legs are upper bounds; tighter
  routes come later from deliberate planning.
- Recorder traces log the player's position every tick, so travel legs (boulder stage ↔ vents ↔
  chambers ↔ rock pile) should be measured from traces. Routes over lava depend on the
  stepping-stone objects (`FOSSIL_VOLCANO_STEPPING*`, ~1000 changes per game) and water throws.
- Points convert to 3.8 XP each (3.895 with prospector). Dying loses the points; mining XP already
  earned is kept.

## Intended architecture

- An engine in plain Java with no client dependencies (`com.volcanicminemdp.engine`): an exact
  simulator plus a discrete Bayesian filter over unknown vent values (directions are known from
  the chamber varbit). Unit-tested by replaying recorded traces.
  - Done: `MineRules` (constants and per-tick rules, time as ticks elapsed since T0), `MineState`
    (immutable state), `Simulator.step(state, event)`. The caller supplies chamber changes,
    whether an event fired, and the re-roll values; the simulator itself is deterministic.
  - `TraceReplayTest` replays every trace in `traces/` (on the test classpath via `build.gradle`)
    and must reproduce every logged vent value and stability update. Add new traces to it.
  - Assumed, not observed: collapse at stability ≤ 0.
  - Done: `VentFilter`, an exact discrete filter over (A, B, C) in 0–100. Each tick
    `advance(chambers, earthquake, ventA, ventB, ventC, stability)` steps every combination with
    the simulator's rules (branching on a silent event where one could matter), then keeps those
    consistent with what the client shows. Stability is shown every tick, so it is a single value,
    not part of the hidden state. Dense 101³ grid (2 × 8 MB), scanned within the bounding box of
    live combinations; a whole game replays in about a quarter of a second.
  - If observations ever rule out everything, the filter resets to everything consistent with the
    current view and counts it in `resets()`. Zero resets is the replay test's pass condition.
  - `Settings.DEFAULT` guesses: start and re-roll ranges uniform 0–100 (not established), silent
    event probability 0.1 per event tick that could matter (game 2 suggests nearer 0.06, game 1
    could not separate silent from visible events). Refine from more traces.
  - `FilterReplayTest` runs each game from the start with vents unknown until checked, prints how
    sharp the belief was before each check, and requires zero resets. With the first-update bonus,
    both games pass. Game 2 had C pinned exactly before its first check and B within 87–91.
  - Done: `Risk.evaluate(belief, ChamberPlan, horizon, settings)`: runs the filter's
    combinations forward under a plan of chamber changes and returns P(collapse), P(below any
    threshold) and P(collapse by each tick). Future events branch stability paths that never
    merge, so they are sampled, as is the belief when it holds more combinations than the budget
    (20,000 runs, systematic resampling); otherwise every combination runs with its own weight.
    The seed is fixed, so the same belief and plan always give the same number, and the planner
    can compare plans on the same draws.
  - The horizon stops at the end of the current half (the 5:00 update, or the last update):
    after the re-roll, risk depends on checks and fixes not yet made, which is the planner's job.
  - Forward event rate 9/78 per cycle tick with a move or update (both games). This is not the
    filter's silent-event setting: ahead of time, an earthquake counts too.
  - `RiskTest` checks against plain stepping (known vents, events everywhere, a planned fix) and
    against brute force over thousands of combinations. `RiskReplayTest` prints what would have
    shown after each update of both games: under 35 ms per evaluation, including the 1,030,301
    combinations just after the re-roll.
  - Not done: starting mid-game (needs T0 from the timer varbit), wiring into the plugin.
  - Next: the planner.
- A planner that evaluates a small set of candidate plans against the posterior, by expected XP/hr.
- A trace recorder (off by default) that writes each game to a file, to confirm the model. Hub
  plugins must do file I/O through `net.runelite.client.util.Filepath`, never `java.io`.

## Policy notes (checked 2026-12-10)

- RuneLite's rejected list includes "Volcanic Mine Helper: removed at Jagex's request" (2018, release
  1.2.13). That plugin (runelite PR #214) had platform timers, a lava-beast prayer overlay, and
  stability, timer and platform notifiers.
- The closest current analogue is "Plugins that predict trap activations in Hallowed Sepulchre:
  removed at Jagex's request".
- UVM's Plugin Hub build at commit 77bcfe9 (2026-11-04) includes its collapse predictor and solo guide.
- Never add menu entries, inject input, or automate anything. Advice is display-only.
