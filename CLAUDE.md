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
- Chambers are already blocked at T0, one or more: A in trace 1, B in trace 2, A and C in game 3,
  A in game 4. After that, chambers change only by the player: unblock by mining it ("You manage
  to clear the blockage."), block by taking a large rock from a rock pile and placing it ("You
  block the chamber with the large rock."). Each block or unblock is a cap flip.
- Unchecked vents read 127. Vents start in 30–70 and re-roll in 25–75 at the 5:00 mark (T0+500):
  the stated ranges (UVM, masterByro), used as the filter's priors until a game conflicts with them.
- Exact values, by brute force over all 101³ combinations against everything shown afterwards
  (2026-12-11, with the first-update +1 and the replay's event ticks):
  - Game 2 start: (45, 70, 59–61).
  - Game 1 start: (38–39, 45–46, 39–40).
  - Game 2 re-roll: (59–60, 46–47, 26–27).
  - **Game 1 re-roll: nothing fits.** Not with one extra event on any cycle tick, and not with
    stability allowed off by one. The closest fits break at t=600, where stability shows 86 against
    85 simulated. The second half is unexplained, and the earlier hand fit that put A at 25 or
    below is not reliable.
  - All nine pinned values lie in 26–70. Under uniform 0–100 that has likelihood (45/101)^9 ≈ 7e-4;
    under 25–75 it is (45/51)^9 ≈ 0.32. Decision (the user): use the stated ranges, and revisit
    only if a game conflicts; a conflict shows up as a filter reset. Both games replay with none.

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
- **Game 4 broke both readings:** its first update fits the formula exactly (six starts fit
  without the +1, none with it, no event at 25), and at e=475 an update came out 1 high mid-game
  (99→97 where every candidate gave −3). Game 1's unexplained t=600 misfit was the same size.
  So an update is sometimes 1 above the formula, most often the first; cause unknown. The filter
  now weighs both at every update (`VentFilter.PLUS_ONE` 0.03, `FIRST_PLUS_ONE` 0.5); forward
  simulation still uses the plain formula plus the first-update +1. All four games replay with
  no reset.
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
- Points (`FOSSIL_MINE_TEMP_PTS`): +1 per hit; +50 per cap flip (at most 6, 300 points: trace 2
  made exactly 6); +50 per vent check (3 per half in trace 2; whether re-checks pay is unknown).
  Fragment hits pay by ore instead: gold +34, mithril +44, adamantite +55, runite +70, and coal +25
  (wiki; this explains trace 1's +25). Finishing the fifth stage pays +100 (wiki; not yet seen).
- Fragment chance per hit rises with each stage (wiki): 1/20, 1/12, 1/8, 1/5, 1/3. Trace 2 had 1,
  3, 4 and 7 fragments in the 41 hits of stages 1–4. With the user's fragment mix (mean 50 points,
  88 base XP), a hit is worth about 3.5 points on stage 1 and 17 on stage 5.
- XP per hit (wiki base values): chip 5, gold 40, mithril 60, adamantite 100, runite 150. Trace 2
  shows 41, 61, 103 and 153–154 for fragments: the user wears the prospector outfit (+2.5%).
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
- Points convert to 3.8 XP each (3.895 with prospector), paid by Petrified Pete after leaving by
  the rope; the recorder stops at phase 0, so traces do not show it. Dying, by collapse or by
  staying past 0:00, loses the points; mining XP already earned is kept. No mining or fixing in
  the last 30 seconds (from T0+950).
- Trips are cheapest during boulder transitions: trace 2 made three flips while the boulder floated
  between stages 3 and 4 and lost 31 ticks of mining in all, against 21–31 for a bare transition.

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
  - `Settings.DEFAULT`: the stated ranges, uniform 30–70 at the start and 25–75 at the re-roll
    (kept until a game conflicts: that would show as a reset). Silent event probability 0.1 per event tick that could matter (game 2 suggests nearer 0.06, game 1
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
  - Done: in game (`LiveGame`, `Advice`, `VolcanicMineMdpOverlay`). The plugin feeds `LiveGame`
    what the client shows (vent, chamber, stability and points varbits, chips and earthquakes from
    game messages, floating-boulder NPCs for finished stages) and steps it one tick behind, so
    everything seen on a tick is in. It re-plans at every stability update and whenever a vent is
    checked or a chamber changes, on its own thread with a copy of the filter (a plan is 1-2.5 s),
    and the overlay shows the vents, the risk if nothing changes and the next step, or LEAVE NOW
    when that is best; "Show plan details" adds the whole plan with times on the game's own clock,
    the expected XP and the leave rule (the user found the full plan too much to read in play).
    Trip names are shortened for it (`Advice.brief`). Display only: it never acts in the game.
    `LiveGameTest` feeds every recorded game through it line by line, as the plugin does, and must
    match the replay at every tick.
  - First play with the advice on (games 7 and 8, `traces/20261211T174806Z.tsv`,
    `traces/20261211T183851Z.tsv`) found three faults, fixed:
    - **A boulder can spawn twice.** In game 8 the stage 3 floating boulder (7812) despawned when
      the user walked off to check vents and spawned again on their return. Stages were counted
      by sightings, so stage 5 was "done" at 2:30 with 45 of its 61 hits made, and the advice was
      LEAVE NOW with stability at 100. A floating boulder now names the stage it ends (7808 stage
      1 ... 7816 stage 5), in `LiveGame` and in `RecordedGame`.
    - **Advice starts after the game does.** It is first worked out a tick or more in, on the
      opening walk, and start trips were offered only at tick 0, so the opening was planned as if
      the player stood at stage 1 (the notes' "check B, check A" from there). Start trips now
      stay on offer until the first chip, timed from the start with stops already past left out,
      and trips out from the boulder wait until the player has reached it.
    - In the lobby the overlay said "Joined mid-game"; it now waits for the game to start, and
      says so only for a game already under way when the plugin started.
  - **A fix after a check is made only if needed** (from game 9, `traces/20261211T190012Z.tsv`:
    the opening said "check A, fix A" before A was seen). A trip's last change to a chamber whose
    vent it has just checked, unknown before, was scored as made whatever the check showed, right
    in about half the runs. It is now made per run only if it drives the vent towards 50, judged
    on the run's vent at the fix (`ChamberPlan.ifNeeded`, in `Risk.paths` and `Risk.rescue`), and
    runs that skip it lose its flip points. Earlier changes of that chamber in the trip (flips
    for points) are made either way. The player decides at the vent from the reading, without
    waiting for the advice to update.
    - The user: a fix for a vent just off 50 costs more time than it is worth. A fix is left out
      when the vent reads 40-60 (`ChamberPlan.NEAR_HALF` = 10), and a run that leaves one out
      gets its time back: the trip's length less the menu's same trip without the fix
      (`PlayerModel.fixSaving`; 20-30 ticks at the start), credited as that much more of its
      last mining. At the start and at 5:00 over six games, bands of 3 to 15 are within a few
      dozen XP of each other; the user chose 40-60, as less to read and decide at the vent.
    - Wording (`Advice.ifNeeded`): the chamber's status is known when the trip starts (and
      followed through the plan's own changes), so such a fix names its one action: a blocked
      chamber's vent rises, so "unblock A if over 60"; an open one's falls, "block A if under 40".
      Plain changes name their action too ("fix B" in the menu reads "block B"), marked "(for
      points)" when, with the vent seen and the trip's time known, it would drive the vent away
      from 50 then (projected at 1-2 a move; in game 8 at 4:00 B sat frozen at 59, so blocking it
      was 50 points for nothing).
  - **Checking after 5:00 against relying on updates** (the user used to skip the checks to get
    nearer a boulder clear). At 5:00 in six full games, best check plan against best plan without
    checks: games 4, 7, 8, 9 (stage 3 nearly done, so B and C are checked on the 3→4 float) check
    by about 900-1,100 XP; games 2 and 6 (30+ hits of stage 3 left, stability 63-66, so the check
    is mid-stage) ride by 300-900. Without checks the plan leaves 170-180 ticks early in 53-60% of
    games, and in 71-81% of those staying would have gone below 10.
  - Games 10 and 11 (`traces/20261211T194604Z.tsv`, `traces/20261211T195939Z.tsv`; between them
    `195707Z`, left at 1:43 in (e=171) with stability falling, which the user agreed with):
    - **Mining is timed at the pace of play**: 3.15 ticks a hit, the mean of 1,377 gaps of at most
      12 ticks in games 4 and 6-11, not 113/41 = 2.76 from one uninterrupted stage. At the old
      pace stage 3 was done well before 5:00, so trips "when stage 3 is done" were offered all
      first half; in play stage 3 ends at 491-594.
    - **Flipping B is cheap from stage 4 and on its float to stage 5**: one rock serves every flip
      (clearing the blockage gives it back), and stage 4's spot is beside chamber B. On the 4→5
      float, 4 flips cost 6-7 ticks over the bare 38 and 6 flips 13 (games 8-11; 1, 2, 3 and 5
      interpolated). Mid-stage 4 they are estimated (fixing B alone 6, each further flip 1-3).
      Without them game 11's plan walked 57 ticks to C for one flip.
    - **Plans leave once the boulder is done**, and may leave from a stage just finished rather
      than walk on to the next for a few hits and its longer way out (stage 5: 53 ticks against
      31 from stage 4), whichever is worth more counting the time saved (`Timeline.natural`).
      Before, every plan left at the last tick, so in a game the boulder would be done early
      every trip was free and the C trip tied with flipping B; staying walked to stage 5 at the
      end, so a pointless double flip that delayed the walk scored 220 XP over staying.
    - **Time saved is counted to 0:00, not 0:30, and to the real exit**: the scorer capped the
      exit at the horizon (0:45 in the second half), so every finish after it was worth the
      same. At 5:00 in game 2 the check plan now leaves early in 14% (was 8%) and trails riding
      it out by 12%: an early exit is worth up to about 700 XP more than before.
    - The advice is re-planned when a stage ends, and planning then counts the rest of the stage
      change (`LiveGame.progress`). Once the boulder is done it reads "Boulder done: head out"
      (it said "keep mining" past 0:45, the last re-plan).
    - Steps are listed in the order they are made, not as chosen (`Planner.inOrder`).
    - Wording: no "rock"; two or more changes of one chamber in a row read "flip B (x4)"; a check
      of a vent seen this half is left out, and its fix then reads as a plain change. The risk
      line reads "Collapse risk" (below the floor of 5, to the end of the half, as is).
  - Gap: on the opening walk, the plan without a start trip still mines from now, as if the
    player were at the boulder, so it competes with start trips on easy terms (the advice can
    alternate between them for a few updates once A is seen).
  - `./gradlew replayAdvice -Ptrace=traces/<file>.tsv` plays a trace through `LiveGame` and
    `Advice` and prints what the overlay would have shown at each update (`-Psteps` for plans).
  - Not done: a game joined mid-way is not followed (the filter needs every update). The timer
    varbit gives T0 (time remaining + elapsed = 1000 ticks, exact when it changes).
  - Done: `Planner.plan(belief, Progress, PlayerModel, settings)`. Receding horizon: it scores
    plans for the rest of the game (stay, or one or two trips from the player's trip menu, plus
    how to leave), recommends the best, and re-plans as the game moves on.
  - **Death is a hard limit, not a cost.** Dying loses the points (most of a game's XP) and the
    character, so a plan may stay only while P(stability below a safety floor of 5, by the time
    the player is out) is at most 1%. The floor is a margin for what the model does not know.
    - Until game 9 it was 0.1% below 10. The user asked for a bolder rule: a plan that is too
      bold shows itself in a collapse, one that is too careful never does. At 5:00 in six games:
      0.1% below 10, 12,546 XP on average; 1% below 5, 12,644, collapsing in 0.19% of runs; 2%
      below 1, 12,708, 0.73%. Little moves because most early exits are real: the runs would
      have fallen. Games 2 and 6 still leave early in about half their runs.
  - **Every plan leaves by a rule, not a time** (`Planner.LeaveRule`). One bad update cannot
    always be escaped before the next one, and a slow fall that is about to turn need not end the
    game (the user), so the rule reads the update history: at each update the player is not
    mid-trip, project stability over the updates that land before they could be out if they
    stayed, starting from the latest change and moving on by how much it just moved (the
    "trend"; stability's change shifts by about 2 per vent per update), clamped to −25..+23. Leave
    if the projected low is within a margin of the floor. Each plan gets the boldest margin, with
    or without the trend, that keeps it within the limit, found by bisection on its runs.
    Plans that are safe without leaving never leave. The change before the re-roll is not carried
    into the first update after it. (The first version gave each plan a fixed leave-by time, as
    if the player would ignore every update to come; that forced early exits in most runs.)
  - Trips are stage-anchored (`TripOption`): from the game start, out from stage k and back, or
    instead of the walk from stage k to k + 1, and the exit. Where the player is depends on the
    stage and the map is wide, so a trip is timed from a stage, not from a point. Times come from
    masterByro's hand-written notes (`UvmTimes`, the same ones UVM's guide copies), plus trips
    measured from the user's own traces (`PlayerModel.TRACE_2_TRIPS`: the triple flip of B during
    the stage 3→4 change, about as quick as a bare stage change). Combined stops are one trip.
    Check trips are not in the notes except from the start and around stage 4; those from stages
    1 and 4 are built from the notes' legs, and those from stage 3 are measured in game 4 (below).
    Stage 2 has none.
  - **Layout.** From trace 2 positions (x/y on plane 1) and a wiki-style map the user shared
    (about 4.1 px a tile; landmarks read off it are ±2 tiles). North is up.
    - Solo has only the middle-lane boulder, on x=3808, stopping at the five middle circles from
      the bottom up: stage 1 at y=10129, 2 at 10137, 3 at 10151, 4 at 10173 (the moving boulder's
      first and last tiles in trace 2), 5 at about 10201 (map), level with north B. The user
      mined from the east side: (3812, 10128), (3812, 10139), (3811, 10153), (3810, 10174).
    - Every vent has a south and a north check point, at opposite ends of the lane: south A
      (3784, 10140), south B about (3809, 10120), south C about (3831, 10138), all level with
      stages 1-2; north A (3787, 10182), north B (3817, 10200), north C (3826, 10194), level with
      stages 4-5. So south points suit early checks and north points late ones; stage 3, where
      the player is at the re-roll, is far from both. South B is nearly free from stage 1 (the
      notes' "B vent to B1: 3t"); "a bit of a run" from stage 3 (the user).
    - Chambers sit mid-map, level with stages 3-4: A about (3787, 10156) on the west, with a rock
      pile at (3787, 10158); B at (3814, 10170-10174) beside the lane, rock pile (3812, 10168); C
      about (3826, 10158) on the east.
    - The stairs are mid-map too, level with stage 3: west (3803, 10161), east (3813, 10161).
      Upstairs (plane 3) it is about 20 ticks to the rope at (3808, 10193), where the user starts
      and leaves ("click on stairs, to rope anim: 20 ticks"). In trace 2 the user stopped mining
      stage 4 at e=923 and was up the east stairs at 934, at the rope at 954.
    - **So the exit's time depends on the stage.** Out means up the rope, not just the stairs
      (the user). `PlayerModel.exitTicks`: plain exit 57, 40, 29, 31, 53 ticks from stages 1-5
      (1 measured in game 3, with two water throws on the way, 17 more than the notes implied;
      4 measured in game 2; 5 measured in game 4, the notes' 49 plus water
      throws; 2 and 3 by distance to the stairs between the two
      measured, not walked yet). Exits checking vents are the notes' from
      stage 5, so from earlier stages they add the walk to stage 5 (overstated: from stage 4,
      leaving via B is about 71 by the legs, 84 this way). At 5:00 in game 2 this moved the
      do-nothing leave-by from 575 to 595.
    - Every way out also carries a 10-tick margin for misclicks (the user's choice;
      `PlayerModel.exitMargin`), on top of the safety floor of 10 stability: leave-by 585 there.
    - Routes include water throws on lava (anim 7738) and jumps (anim 4365), so leg times are
      measured, not derived from distance. The recorder logs position each tick, so every direct
      walk between landmarks is a leg time; trips become sums of legs. Game 2's routes were
      deliberately unusual (the user checked every vent for the model), so its legs are not typical.
    - Game 3 (`traces/20261211T054053Z.tsv`, left in stage 1) timed the user's standard opening:
      west stairs, a rock from the pile by chamber A (22, with a water throw), south A seen at
      40, south B at 61, first swing at stage 1 at 67 (`start: rock, check A, check B
      (measured)`); and the stage 1 exit above. The opening's route is tick-for-tick the same as
      game 2's up to the A check.
    - Game 4 (`traces/20261211T054511Z.tsv`, a full game): the same opening, but from south A
      straight back to unblock chamber A, which is at (3786, 10155): fixed at 52, south B at 80,
      first swing 85. At e=476, mid-stage 3, to north B (seen +38) and north C (+52), a rock from
      the pile by chamber B on the way back, swinging at stage 3 again at +81. The stage 3→4
      change with four flips of B took 32 ticks from the last chip to the first swing, the same as
      game 2's triple flip. Stage 4's spot is within reach of chamber B. Stage 5 exit: 53.
      Stage chips: 1 87-218, 2 246-370, 3 393-591, 4 625-751, 5 789-936.
    - Game 5 (`traces/20261211T060727Z.tsv`): from the start straight to north B (seen 38), north
      C (52, the same 14 as game 4), then out: east stairs 75, rope 95, so north C to out is 43.
      With the notes' 70 for leaving past B and C from stage 5, that leaves about 13 for stage 5
      to north B, which fits.
    - Checking B and C during the boulder's 3→4 float is modelled from game 4's legs (72 ticks
      from the last chip at stage 3 to swinging at stage 4, versus 26 direct). It is the trip to
      time next: recorded as it is played, the extra over a bare change is read off the positions.
    - Game 6 (`traces/20261211T170011Z.tsv`, a full game) timed rescue-like trips, last chip to
      next chip. From stage 1: chamber B cleared (+55) and a rock taken, 94 (the notes: 69). From
      stage 3: north B +39, north C +54, chamber B blocked and cleared for two flips with the rock
      carried from stage 1 (+68, +75), C blocked +106, back at +121. From stage 4: north B +27,
      north C +43, a rock and B blocked +61, C cleared +91, back at +112. Stage 4's spot is beside
      chamber B; chamber C to stage 4 is about 21.
    - **Checked vents stay known for the half** (the user confirms the display keeps them). The
      client got B's value at every move from its check at 542 to the end of stage 3, while the
      user was at the boulder; C went unlogged from 580 to 790 only because it was frozen (in
      band, with B in band). The stage 4 walk to the vents was for timing; a fix-only trip from
      stage 4 (B beside the spot, C and back) is about 57.
    - "Check B and C, fix only B" is a strategy the user uses: trips from stages 3 and 4 (85, 65)
      and fixing B alone once known (25 from stage 3, 6 from stage 4) are built from game 6's legs.
    - Timings still wanted: once each, fix chamber C, and leave via north B and C. South C from
      stage 3 is the open question for cheap second-half checks.
  - `Timeline` turns a plan into ticks. A mid-stage trip pushes all later mining back, so it costs
    the last mining of the game whenever it is made; a trip at a stage change costs only its extra
    over the direct walk; if the boulder would be finished with time to spare, a trip costs only
    the time it adds before leaving (at the cycle's XP rate, below).
    (The first planner version used 12-tick placeholder trips and predicted finishing the boulder,
    which made early flips look free; with real trip lengths that slack is gone.)
  - Value: in-game XP until leaving + 3.8 XP per point × the XP bonus × P(survive) × points when
    out: held, mined, 50 per flip while any of the 6 remain, 50 per check of an unchecked vent;
    plus 11 XP per tick out before 0:00 (XP per hour, below).
  - `Risk.draw` makes the runs once per belief and every plan is scored on them; 4,000 runs per
    plan, a few hundred plans, under a second on this machine.
  - Plans may not put a stop past the end of the current half: those are next half's decisions.
  - **Fix before leaving** (`LeaveRule.rescueMargin`). A plan's trips are fixed, so without this
    a run whose fixes turn out wrong could only leave; a player would go and fix instead (the
    user: leaving early should be rare). A rescue is a second, higher margin on the same
    projection: the first time it fires, the run checks B and C unless they are known this half,
    and sets the ones that need it towards 50 (A is left: the user ignores it from stage 3 on),
    `Risk.rescue` re-running it from there. What it costs and when each fix lands depend on the
    stage, on whether B and C are known and on which need changing (`Planner.RESCUE`, from game
    6): from stage 4 with both known, fixing B alone is 6 ticks; checking both first and fixing
    both, 112. It then carries on under the leave margin, which may still end it mid-trip. It has
    to fire well before leaving would: a fix turns stability round slowly (vents move 1-2 per
    move), so a rescue set off at the leave margin only delays leaving by an update. Rescues are
    searched (15, 30 or 50 above the leave margin) only for the 30 best plans that leave early.
    - **Why leaving early matters:** points per hit rise from 3.5 at stage 1 to 17.4 at stage 5
      (fragments), so a tick of mining is worth about 8 XP at stage 1 and 37 at stage 5, bonus
      included; stage 5 is about 6,500 XP, near half a game. Leaving 150 ticks early in the
      second half costs 3,000-5,000 XP; a stage 3 fixing detour of 40-80 ticks, 600-1,300.
    - Before rescues, early leaves happened only at 5:00 (nothing in the new half checked), 140-170
      ticks early, and 54-77% of those runs would really have gone below the floor.
    - **The answer hangs on the rescue's cost.** At 5:00 in game 2, with every vent fixed: 110 ticks
      (fix at +80) gives 11,247 XP, leaving early in 14% and rescuing in 9%; 60 ticks (fix at +40)
      would give 12,322, leaving early in 3% and rescuing in 42%. Game 4: 12,335 (unchanged) against
      13,188. With game 6's timings, game 2 at 5:00 gets 11,243 (rescuing in 8%, leaving early in
      14%) and game 4 is unchanged: nothing is known at 5:00, so a rescue then has to check first
      (81-121 ticks), and checking early to make later rescues cheap does not pay either (the
      stage 3 check plan rises from 9,279 to 9,820 with rescues in its branches, still behind,
      and searching them there takes 10-13 s, so it is off). The early leaves that remain are
      mostly real: most of those runs would have gone below the floor.
    - Held out, game 2's rescue plan has 0.16% risk against the 0.1% limit (search optimism).
    - A check plan's branches are re-scored with rescues (only the way on each branch chose, so
      one rescue search a branch and no slower). After the check the vents are known, so a rescue
      is a cheap fix, not a check: at 5:00 in game 2 the best check plan's early leaves fall from
      10% to 3%. It still trails riding it out there (10,035 against 10,365, leaving early in 53%),
      about the 3% the planner allows for its own optimism: a check-and-fix trip costs mining in
      every run, leaving only in the bad ones. In game 4 the check plan is best (12,534, 2%).
  - **Plans may not change a chamber blind** (the user: after 5:00 B cannot be fixed without
    checking it first). A plan may change a chamber only if its vent was checked this half by
    then, or the filter is at least 90% sure which side of 50 it is on (`Planner.SURE`); a block
    and an unblock within one vent move, for flip points, leave it as it was and are allowed
    (`Timeline.blindChange`). Before this, plans fixed A or flipped B an odd number of times with
    the vent unknown, a 50/50 that also earned flip points.
  - The trip menu has fixing C, and B and C, once known (from stages 3 and 4, game 6's legs), and a
    check plan's fix can start as soon as the player is back from the check, however late that is.
  - **XP per hour, not per game.** Leaving early starts the next game sooner, so each tick out
    before the end is worth the cycle's XP rate (`Settings.xpPerTickSaved`, 11: about 12,000 XP a
    game over 950 ticks plus a minute between games, the user's estimate). Before it was added,
    the advice at every update from 5:00 on in games 2, 4 and 6 was the same at 26 of 27 points
    with or without it (game 6 at 5:00 dropped its rescue and left early in 60% of runs, not 47%).
    At 5:00 in game 2 the check plan now trails riding it out by 8%, not 3%, leaving early in 8%.
    Values shown are XP plus that time credit ("Worth from here" in the overlay).
  - **Checks are planned for what they reveal** (`Planner.checkThenDecide`). A check plan is a trip
    checking at least one unchecked vent, then one decision: runs (16,000 for these) are grouped
    by the readings in bins of 5, and each group gets its best way on (stay, one more trip, a way
    out), each with its own leave rule. Its value is the groups' values weighted by their chance.
    A check from the current stage starts at once, since a mid-stage trip costs the same whenever
    made. A check plan is held to the limit on leaving straight after the check, which it commits
    to; the choices after it only value the check, since the planner runs again on what is seen.
    - Choosing per group on the same runs is optimistic; `PlannerReplayTest` re-scores check
      plans and leave rules on fresh runs (seed 2) and requires the value within 3%.
  - **Waiting is a leave rule, not a plan of its own.** "Keep mining and see what the updates
    say" was first planned like a check (`waitThenDecide`, one decision at a coming update); the
    leave rule replaced it, since it decides at every update.
    - At 5:00 in game 2 (stability 63, nothing checked, every chamber open): fixed leave-by times
      gave 3,940 XP for the best plan without checks, a check detour 8,078, one wait 8,102. With
      leave rules the best is fixing A from stage 3 and flipping B on the 3→4 float: 11,213 XP,
      0.08% risk, leaving early in 17% of runs (11,215 on fresh runs). In game 4 at 5:00: 12,335,
      fresh 12,339. Doing nothing after 5:00 with every chamber open still puts 45% of runs below
      the floor by the end; it is fixing, not leaving, that lets a game run to the end.
  - **Chambers at 5:00 do not matter** (the user's point, checked). The re-roll draws each vent
    evenly from 25–75 and every rule is symmetric about 50, so any setting is right half the time:
    doing nothing after 5:00 puts 44.5–44.8% of runs below 10 whatever the chambers, and the
    planner's second-half value moved by at most 1.6% across all eight settings (blocking costs a
    rock, unblocking does not).
  - **The first half sees the second** (`SecondHalf`). First-half plans are scored to the re-roll;
    each run still in at 5:00 then takes the second half's expected XP and points from a table at
    the stability it reached and the boulder progress and flips the plan has by then (points held
    at 5:00 are added on top, kept or lost with the run). The table is the planner's own best plan
    at 5:00 on a grid (stability 10–100 by 10, hits done 0–225 by 15, flips used 0–6 by 2; 640
    entries), with every chamber open, interpolated between points. It is built in parallel with a
    quarter of the planner's runs (`SecondHalf.BUILD`: 1,000 a plan, 4,000 a check plan), in about
    70 s; an entry averages a whole second half, so it takes the noise. It is written beside the
    old table and moved over it when complete, so a stopped build leaves the old one. It lives in
    `src/main/resources` and must be rebuilt (`./gradlew buildSecondHalf`) after changing the
    model, rules or planner; `SecondHalfTest` recomputes two entries and fails on a stale table.
    Second-half death risk is not added to first-half plans: the table's plans already keep it
    under the limit. Game 2's first-half values fell by 350–950 XP against assuming the second
    half survivable and mined as planned.
  - Plans are scored in parallel: about 2 s at tick 50 and 1 s at 5:00 on this machine.
  - Known gaps, most important first:
    1. A check plan decides once after its check; what it does next is scored as if nothing more
       were learnt from checks (updates are read, by the leave rule). A fix right after a check,
       on the spot, is not a continuation unless the trip menu has it as one trip.
    2. Exit times from stages 2 and 3 are estimates, and exits with checks from stages 1-4 are
       built from stage 5's.
    3. Most trip times are one other player's estimates. Trips should become sums of measured
       legs between landmarks (a fixed table, not one that learns as the user plays).
    4. Rescue timings for stages 1, 2 and 5 are borrowed from stages 3 and 4, and a rescue fixes
       perfectly, judged on the vents when it is set off.
    5. The in-game advice has been played in games 7-11 only.
- A planner that evaluates a small set of candidate plans against the posterior, by expected XP.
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
