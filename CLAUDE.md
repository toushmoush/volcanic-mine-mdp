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
`masterByro/volcanicMine`. Treat every line as a hypothesis until recorded traces confirm it.

- Tick = 0.6 s. Vents move every 10 ticks and stability updates every 25. The gaps between stability
  updates therefore alternate between 2 and 3 vent moves.
- Vent drift: up 2 per move if its chamber is blocked, down 2 if unblocked. Only 1 inside 41–59.
  If A is in 41–59, B and C each move 1 less. If B is in 41–59, C moves 1 less. Clamped 0–100.
- Stability change = −25 + Σ s(v), where s(v) = ceil(16·(50−|50−v|)/50). Stability starts at 50 and
  is capped at 100. The last update is at 0:45; at 0:30 stability is set to 5%.
- The unexplained ±1 per update ("ε"): UVM assumes {0,+1} for solo, and masterByro's Python alternates
  0/1. UVM's own 2023–24 solo logs fit the formula exactly on 11 of 17 updates, with misses of +1 and
  −1 that tend to persist within a game. Unresolved.
- Vents start uniform in 30–70 (assumed) and re-roll at the 5:00 mark, to 25–75 for solo per UVM's
  reading of the 2024-05-08 change.
- masterByro's Python uses ceil(d/3) per vent instead. The available logs favour 16/50.
- Boulder: stages of 41/41/41/41/61 HP. In solo every successful hit removes 1 HP ("chip off" or
  "mine out ... fragment" chat messages).
- Rewards: cap (block or unblock) 50 points, at most 300 per game; vent check 50 points; full boulder
  +100. Points convert to 3.8 XP each (3.895 with prospector). Dying loses the points; mining XP
  already earned is kept.

## Intended architecture

- An engine in plain Java with no client dependencies: an exact simulator plus a discrete Bayesian
  filter over unknown vent values (directions are known from the chamber varbit). Unit-tested by
  replaying recorded traces.
- A planner that evaluates a small set of candidate plans against the posterior, by expected XP/hr.
- A dev-only trace recorder first, to confirm the model. Hub plugins must do file I/O through
  `net.runelite.client.util.Filepath`, never `java.io`.

## Policy notes (checked 2026-12-10)

- RuneLite's rejected list includes "Volcanic Mine Helper: removed at Jagex's request" (2018, release
  1.2.13). That plugin (runelite PR #214) had platform timers, a lava-beast prayer overlay, and
  stability, timer and platform notifiers.
- The closest current analogue is "Plugins that predict trap activations in Hallowed Sepulchre:
  removed at Jagex's request".
- UVM's Plugin Hub build at commit 77bcfe9 (2026-11-04) includes its collapse predictor and solo guide.
- Never add menu entries, inject input, or automate anything. Advice is display-only.

## Git identity

This repo is published under a pseudonym. Commit only with the repo-local `user.name` and the
GitHub noreply `user.email`. Never use the machine's global git identity, and never put a real name,
email or username in committed files. A local `.git/hooks/pre-commit` refuses commits whose author
or committer email is not a `@users.noreply.github.com` address, or whose timestamp offset is not
`+0000`. That hook is not committed, so recreate it if the repo is ever re-cloned.

Commits are recorded in UTC. Commit with `git ci` (a repo-local alias for `TZ=UTC git commit`) or
prefix git with `TZ=UTC`. An IDE commit without `TZ=UTC` in its environment is refused by the hook.
Rebases and amends need `TZ=UTC` too, because they rewrite the committer timestamp.
