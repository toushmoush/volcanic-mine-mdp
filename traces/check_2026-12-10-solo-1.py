"""Check run1 (first solo trace) against the vent/stability model.

Model: vents move every 10 ticks (ticks = 2 mod 10 here), order C, B, A, each seeing the others'
pre-move values. Speed 2, or 1 inside 41-59; C slowed 1 per A/B in band, B slowed 1 if A in band.
Stability updates every 25 ticks: delta = -25 + sum ceil(16 * (50 - |50 - v|) / 50), using
post-move vent values, capped at 100.  Some move ticks are skipped (observed), passed in as `skips`.
"""
import itertools
import math
import sys
from collections import defaultdict

rows = [l.split() for l in open(sys.argv[1])]
log = [(int(t), name, int(v)) for t, name, _, v in rows]

def s(v):
    return math.ceil(16 * (50 - abs(50 - v)) / 50)

def band(v):
    return 41 <= v <= 59

def step(v, up, slow):
    speed = max((1 if band(v) else 2) - slow, 0)
    return min(100, max(0, v + speed if up else v - speed))

def move(a, b, c, dirs):
    ua, ub, uc = dirs
    nc = step(c, uc, band(a) + band(b))
    nb = step(b, ub, band(a))
    na = step(a, ua, 0)
    return na, nb, nc

# Observed values per tick.
obs = defaultdict(dict)
for t, name, v in log:
    obs[t][name] = v
stab = {t: d["stability"] for t, d in obs.items() if "stability" in d}
chamber = sorted((t, d["chamberStatus"]) for t, d in obs.items() if "chamberStatus" in d)

def dirs_at(t):
    st = 0
    for ct, v in chamber:
        if ct <= t:
            st = v
    return bool(st & 1), bool(st & 2), bool(st & 4)

def vent_obs(t, name):
    return obs.get(t, {}).get(name)

def simulate(start, a, b, c, end, skips, known, upd_ticks, prev_stab):
    """Run from `start` (values a,b,c already current) to `end`. `known` names the vents whose
    logged changes must match. Returns list of (tick, observed, predicted delta) or None."""
    out = []
    t = start
    s_prev = prev_stab
    while t < end:
        t += 1
        if t % 10 == 2 and t not in skips:
            a, b, c = move(a, b, c, dirs_at(t))
        for name, val in (("ventA", a), ("ventB", b), ("ventC", c)):
            if name in known(t):
                o = vent_obs(t, name)
                if o is not None and o != 127 and o != val:
                    return None
        if t in upd_ticks:
            pred = -25 + s(a) + s(b) + s(c)
            out.append((t, stab[t] - s_prev, pred, stab[t]))
            s_prev = stab[t]
    return out

def report(title, results):
    print(title)
    for desc, res in results:
        print("  ", desc)
        for t, d_obs, d_pred, after in res:
            cens = after == 100 and d_obs < d_pred
            mark = "ok" if d_obs == d_pred else ("ok (capped at 100)" if cens else f"MISS {d_obs - d_pred:+d}")
            print(f"     t={t} observed {d_obs:+d} predicted {d_pred:+d}  {mark}")

# ---- First half: A known from 286, B=44 from 292 (A in band, so B frozen), C unknown.
upd1 = [t for t in sorted(stab) if 292 <= t <= 717]
first = []
for c0 in range(0, 101):
    for skip612_c in (True, False):
        # A, B skips are observed at 372, 582, 612, 702. Optionally let C still move at 612.
        res = []
        a, b, c = 45, 44, c0
        t = 292
        prev = stab[292]
        ok = True
        # step manually so C's 612 skip can differ
        while t < 717:
            t += 1
            if t % 10 == 2 and t not in (372, 582, 612, 702):
                a, b, c = move(a, b, c, dirs_at(t))
            elif t == 612 and not skip612_c:
                c = step(c, dirs_at(t)[2], band(a) + band(b))
            for name, val in (("ventA", a), ("ventB", b)):
                o = vent_obs(t, name)
                if o is not None and o != val:
                    ok = False
            if t in stab:
                res.append((t, stab[t] - prev, -25 + s(a) + s(b) + s(c), stab[t]))
                prev = stab[t]
        if not ok:
            continue
        misses = sum(1 for _, o, p, after in res if o != p and not (after == 100 and o < p))
        # The 292 update itself (C before any movement since c0 is the 292 post-move value).
        d292 = stab[292] - stab[267]
        miss292 = d292 != -25 + s(45) + s(44) + s(c0)
        first.append((misses + miss292, c0, skip612_c, res, d292, -25 + s(45) + s(44) + s(c0)))
first.sort(key=lambda r: r[0])
print("First half, unknown C at tick 292: best fits (misses, C, C skips 612)")
for m, c0, sk, *_ in first[:6]:
    print(f"   misses={m} C292={c0} C skips 612={sk}")
m, c0, sk, res, d292, p292 = first[0]
report(f"Best first-half fit, C292={c0}:", [("", [(292, d292, p292, stab[292])] + res)])
print(f"   742 (5:00): observed {stab[742] - stab[717]:+d}")

# ---- Second half: reroll at 742. A unknown throughout, B known from 823, C from 839.
upd2 = [t for t in sorted(stab) if 767 <= t <= 917]
cands = []
early = [762, 792, 822]  # unobservable move ticks on the 12-mod-30 class
for skipset in itertools.chain.from_iterable(itertools.combinations(early, k) for k in range(4)):
    skips = set(skipset) | {1032, 1092}
    for a0 in range(25, 76):
        for b0 in range(25, 76):
            for c0 in range(25, 76):
                def known(t):
                    k = set()
                    if t >= 823:
                        k.add("ventB")
                    if t >= 839:
                        k.add("ventC")
                    return k
                # quick vent-only check at the first observations
                a, b, c = a0, b0, c0
                t = 742
                bad = False
                while t < 839:
                    t += 1
                    if t % 10 == 2 and t not in skips:
                        a, b, c = move(a, b, c, dirs_at(t))
                    if t == 823 and b != 48:
                        bad = True
                        break
                if bad or c != 59:
                    continue
                res = simulate(742, a0, b0, c0, 1182, skips, known, set(upd2), stab[742])
                if res is None:
                    continue
                misses = sum(1 for _, o, p, after in res if o != p and not (after == 100 and o < p))
                cands.append((misses, a0, b0, c0, skipset, res))
cands.sort(key=lambda r: r[0])
print(f"\nSecond half: {len(cands)} reroll candidates match every logged B and C value")
by_m = defaultdict(int)
for r in cands:
    by_m[r[0]] += 1
print("   stability misses -> candidates:", dict(sorted(by_m.items())))
for m, a0, b0, c0, sk, res in cands[:5]:
    print(f"   misses={m} A0={a0} B0={b0} C0={c0} unseen skips={sk}")
if cands:
    m, a0, b0, c0, sk, res = cands[0]
    report(f"Best second-half fit (A0={a0} B0={b0} C0={c0}, skips {sk}):", [("", res)])
