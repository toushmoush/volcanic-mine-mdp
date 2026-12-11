"""Check a recorder trace (TSV, format 1 or 2) against the vent and stability model in CLAUDE.md.

Usage: python check_trace.py TRACE.tsv

Uses only logged values (no inference about unchecked vents):
  * every vent move tick where all checked vents' previous values are known is compared with the
    model's one-step prediction; a tick where no vent moved is reported as a skip;
  * every stability update where all three vents are known is compared with the formula.
Ticks are also reported relative to T0 (the phase 1 -> 2 tick), mod 30 and mod 15, alongside game
messages about earthquakes.
"""
import math
import sys
from collections import defaultdict


def s(v):
    return math.ceil(16 * (50 - abs(50 - v)) / 50)


def band(v):
    return 41 <= v <= 59


def step(v, up, slow):
    speed = max((1 if band(v) else 2) - slow, 0)
    return min(100, max(0, v + speed if up else v - speed))


def load(path):
    ticks = defaultdict(list)
    for line in open(path, encoding="utf-8"):
        if line.startswith("#"):
            continue
        tick, kind, *fields = line.rstrip("\n").split("\t")
        ticks[int(tick)].append((kind, fields))
    return ticks


def main(path):
    ticks = load(path)
    vents = {"ventA": None, "ventB": None, "ventC": None}
    chamber = 0
    stability = None
    t0 = None
    quakes = []
    moves, skips, misses_v, upd_ok, upd_bad, upd_capped = 0, [], [], 0, [], 0

    for t in sorted(ticks):
        events = ticks[t]
        new = dict(vents)
        new_chamber, new_stab, phase = chamber, None, None
        for kind, f in events:
            if kind == "var":
                name, value = f[0], int(f[1])
                if name in new:
                    new[name] = None if value == 127 else value
                elif name == "chamberStatus":
                    new_chamber = value
                elif name == "stability":
                    new_stab = value
                elif name == "phase":
                    phase = value
            elif kind == "chat" and "earthquake" in f[1]:
                quakes.append((t, f[1]))
        if phase == 2 and t0 is None:
            t0 = t
        in_game = t0 is not None and (phase is None or phase == 2)

        # Vent move check: on move ticks, predict from previous values with the current chamber.
        if in_game and t > t0 and (t - t0) % 10 == 0 and all(v is not None for v in vents.values()):
            a, b, c = vents["ventA"], vents["ventB"], vents["ventC"]
            up = (bool(new_chamber & 1), bool(new_chamber & 2), bool(new_chamber & 4))
            pred = {
                "ventC": step(c, up[2], band(a) + band(b)),
                "ventB": step(b, up[1], band(a)),
                "ventA": step(a, up[0], 0),
            }
            # Newly checked or re-rolled vents in this tick are not a move observation.
            if all(new[k] is not None for k in pred):
                moves += 1
                if all(new[k] == vents[k] for k in pred) and pred != vents:
                    skips.append(t)
                elif any(new[k] != pred[k] for k in pred):
                    misses_v.append((t, dict(vents), dict(new), pred))

        if new_stab is not None and stability is not None and in_game:
            known = all(v is not None for v in new.values())
            if known:
                d_obs = new_stab - stability
                d_pred = -25 + sum(s(v) for v in new.values())
                if d_obs == d_pred:
                    upd_ok += 1
                elif new_stab == 100 and d_obs < d_pred:
                    upd_capped += 1
                else:
                    upd_bad.append((t, d_obs, d_pred, dict(new)))
        if new_stab is not None:
            stability = new_stab
        vents, chamber = new, new_chamber

    rel = lambda t: f"T0+{t - t0} (mod 30 = {(t - t0) % 30}, mod 15 = {(t - t0) % 15})"
    print(f"T0 = {t0}")
    print(f"vent moves checked: {moves}; skips: {len(skips)}; other mismatches: {len(misses_v)}")
    for t in skips:
        print("   skip at", t, rel(t))
    for t, before, after, pred in misses_v:
        print("   MISMATCH at", t, rel(t), "before", before, "after", after, "predicted", pred)
    print(f"stability updates with all vents known: {upd_ok} exact, {upd_capped} capped, "
          f"{len(upd_bad)} wrong")
    for t, o, p, v in upd_bad:
        print(f"   WRONG at {t} {rel(t)}: observed {o:+d}, predicted {p:+d}, vents {v}")
    print("earthquake messages:")
    for t, msg in quakes:
        print("  ", t, rel(t), msg)


if __name__ == "__main__":
    main(sys.argv[1])
