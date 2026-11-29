"""Tiny voxel toolkit: numpy volume -> recorder build file."""
import numpy as np

AIR = 'air'

def _hash(ix, iy, iz, seed):
    h = (ix.astype(np.int64) * 374761393 + iy.astype(np.int64) * 668265263 + iz.astype(np.int64) * 2147483647 + seed * 144665) & 0xFFFFFFFF
    h = ((h ^ (h >> 13)) * 1274126177) & 0xFFFFFFFF
    h = ((h ^ (h >> 16)) * 2246822519) & 0xFFFFFFFF
    return ((h ^ (h >> 15)) & 0xFFFFFF) / float(0xFFFFFF)

def rnd(x, y, z, seed=0):
    x, y, z = np.broadcast_arrays(np.asarray(x), np.asarray(y), np.asarray(z))
    return _hash(x, y, z, seed)

def noise3(x, y, z, seed=0):
    x, y, z = np.broadcast_arrays(np.asarray(x, float), np.asarray(y, float), np.asarray(z, float))
    ix, iy, iz = np.floor(x).astype(np.int64), np.floor(y).astype(np.int64), np.floor(z).astype(np.int64)
    fx, fy, fz = x - ix, y - iy, z - iz
    fx, fy, fz = [f * f * f * (f * (f * 6 - 15) + 10) for f in (fx, fy, fz)]
    def c(a, b, d): return _hash(ix + a, iy + b, iz + d, seed)
    l = lambda a, b, t: a + (b - a) * t
    return l(l(l(c(0,0,0), c(1,0,0), fx), l(c(0,1,0), c(1,1,0), fx), fy),
             l(l(c(0,0,1), c(1,0,1), fx), l(c(0,1,1), c(1,1,1), fx), fy), fz)

def fbm(x, y, z, oct=4, seed=0):
    s, a, t = 0, 0.5, 0
    for i in range(oct):
        s = s + a * noise3(np.asarray(x) * 2**i + 17.3 * i, np.asarray(y) * 2**i + 5.1 * i, np.asarray(z) * 2**i + 9.7 * i, seed + i)
        t += a; a *= 0.5
    return s / t

def sstep(a, b, x):
    t = np.clip((np.asarray(x, float) - a) / (b - a), 0, 1)
    return t * t * (3 - 2 * t)

class Vox:
    def __init__(s, x0, y0, z0, x1, y1, z1):
        s.o = (x0, y0, z0); s.hi = (x1, y1, z1)
        s.a = np.full((y1 - y0 + 1, z1 - z0 + 1, x1 - x0 + 1), -1, np.int16)
        s.pal = []; s.idx = {}; s.cmds = []; s.late = []
    def p(s, st):
        st = st.replace('minecraft:', '')
        if st not in s.idx: s.idx[st] = len(s.pal); s.pal.append(st)
        return s.idx[st]
    def grid(s):
        x0, y0, z0 = s.o; x1, y1, z1 = s.hi
        Y, Z, X = np.meshgrid(np.arange(y0, y1 + 1), np.arange(z0, z1 + 1), np.arange(x0, x1 + 1), indexing='ij', sparse=True)
        return X, Y, Z
    def inside(s, x, y, z):
        return all(l <= c <= h for c, l, h in zip((x, y, z), s.o, s.hi))
    def set(s, x, y, z, st):
        x, y, z = int(round(x)), int(round(y)), int(round(z))
        if s.inside(x, y, z): s.a[y - s.o[1], z - s.o[2], x - s.o[0]] = s.p(st)
    def get(s, x, y, z):
        if not s.inside(x, y, z): return None
        i = s.a[int(y) - s.o[1], int(z) - s.o[2], int(x) - s.o[0]]
        return None if i < 0 else s.pal[i]
    def isair(s, x, y, z):
        g = s.get(x, y, z); return g is None or g == AIR
    def fill(s, x1, y1, z1, x2, y2, z2, st):
        x1, x2 = sorted((int(x1), int(x2))); y1, y2 = sorted((int(y1), int(y2))); z1, z2 = sorted((int(z1), int(z2)))
        o = s.o
        x1 = max(x1, o[0]); y1 = max(y1, o[1]); z1 = max(z1, o[2])
        if x2 < x1 or y2 < y1 or z2 < z1: return
        if isinstance(st, str):
            s.a[y1 - o[1]:y2 - o[1] + 1, z1 - o[2]:z2 - o[2] + 1, x1 - o[0]:x2 - o[0] + 1] = s.p(st)
        else:
            for y in range(y1, y2 + 1):
                for z in range(z1, z2 + 1):
                    for x in range(x1, x2 + 1): s.set(x, y, z, st(x, y, z))
    def mask(s, m, st):
        m = np.broadcast_to(m, s.a.shape)
        s.a[m] = s.p(st)
    def mix(s, m, choices, scale=0, seed=0):
        """choices: [(weight, state)]; scale 0 = white noise, else coherent noise."""
        m = np.broadcast_to(m, s.a.shape)
        yi, zi, xi = np.nonzero(m)
        if len(xi) == 0: return
        x, y, z = xi + s.o[0], yi + s.o[1], zi + s.o[2]
        if scale:
            r = fbm(x / scale, y / scale, z / scale, 3, seed)
            r = np.clip((r - 0.5) * 2.1 + 0.5 + (rnd(x, y, z, seed + 9) - .5) * .18, 0, .9999)
        else: r = rnd(x, y, z, seed) * .9999
        tot = sum(w for w, _ in choices); c = 0
        out = np.full(len(x), s.p(choices[-1][1]), np.int16)
        done = np.zeros(len(x), bool)
        for w, st in choices:
            c += w / tot
            sel = (~done) & (r < c); out[sel] = s.p(st); done |= sel
        s.a[yi, zi, xi] = out
    def flipz(s):
        """Mirror north<->south (volume must be z-symmetric)."""
        s.a = s.a[:, ::-1, :].copy()
        sw = lambda q: q.replace('facing=north', '@').replace('facing=south', 'facing=north').replace('@', 'facing=south')
        s.pal = [sw(q) for q in s.pal]; s.idx = {q: i for i, q in enumerate(s.pal)}
        s.late = [(x, y, -z, sw(q)) for x, y, z, q in s.late]
    def m_is(s, *names):
        return np.isin(s.a, [s.idx[n] for n in names if n in s.idx])
    def place(s, x, y, z, st): s.late.append((int(x), int(y), int(z), st))
    def cmd(s, c): s.cmds.append(c)
    def audit(s):
        """Every chain must run into a chain/solid support at its top (both ends if horizontal); every lantern must touch its support."""
        soft = ('air', 'water', 'lava', 'leaves', 'glass_pane', 'iron_bars', 'short_grass', 'fern', 'lantern', 'chain', 'torch', 'door', 'fire', 'end_rod', 'lily_pad', 'lightning_rod')
        base = lambda g: (g or AIR).split('[')[0]
        late = {(x, y, z): st for x, y, z, st in s.late}
        get = lambda x, y, z: late.get((x, y, z)) or s.get(x, y, z)
        solid = lambda g: base(g) == 'sea_lantern' or not any(base(g) == k or base(g).endswith('_' + k) for k in soft)
        axis = lambda g: 'x' if 'axis=x' in g else 'z' if 'axis=z' in g else 'y'
        ischain = lambda g, a: base(g).endswith('chain') and axis(g) == a
        cells = list(late.items())
        for st, i in s.idx.items():
            if base(st).endswith(('chain', 'lantern', 'bell')) and base(st) != 'sea_lantern':
                cells += [((x + s.o[0], y + s.o[1], z + s.o[2]), st) for y, z, x in zip(*np.nonzero(s.a == i))]
        bad = []
        for (x, y, z), st in cells:
            b, a = base(st), axis(st)
            up, dn = get(x, y + 1, z), get(x, y - 1, z)
            if b.endswith('chain'):
                e = [up] if a == 'y' else [get(x - (a == 'x'), y, z - (a == 'z')), get(x + (a == 'x'), y, z + (a == 'z'))]
                ok = all(ischain(g, a) or solid(g) for g in e)
            elif b.endswith('bell'): ok = 'ceiling' not in st or solid(up)
            elif b.endswith('lantern') and b != 'sea_lantern': ok = (ischain(up, 'y') or solid(up)) if 'hanging=true' in st else solid(dn)
            else: continue
            if not ok: bad.append((int(x), int(y), int(z), st))
        print('audit: %d chains/lanterns/bells, %d unsupported' % (len(cells), len(bad)), bad[:40])
        return bad
    def dump(s, f):
        if s.audit(): raise SystemExit('unsupported chains/lanterns')
        for (x, y, z, st) in s.late: s.p(st)
        x0, y0, z0 = s.o
        with open(f, 'w', newline='\n') as w:
            for p in s.pal: w.write('P ' + p + '\n')
            for yi in range(s.a.shape[0]):
                L = s.a[yi]
                if (L < 0).all(): continue
                for zi in range(L.shape[0]):
                    r = L[zi]
                    b = np.flatnonzero(np.diff(r)) + 1
                    st = np.concatenate(([0], b)); en = np.concatenate((b, [len(r)]))
                    for u, v in zip(st, en):
                        if r[u] >= 0: w.write(f'R {x0+u} {x0+v-1} {y0+yi} {z0+zi} {r[u]}\n')
            for (x, y, z, st) in s.late:
                w.write(f'B {x} {y} {z} {x} {y} {z} {s.p(st)}\n')
            for c in s.cmds: w.write('C ' + c + '\n')

def disc(v, cx, y, cz, r, st, r0=-1):
    R = int(np.ceil(r)) + 1
    for x in range(-R, R + 1):
        for z in range(-R, R + 1):
            d = (x * x + z * z) ** .5
            if r0 < d <= r: v.set(cx + x, y, cz + z, st if isinstance(st, str) else st(cx + x, y, cz + z))

def line(v, p0, p1, st, r=0):
    p0, p1 = np.array(p0, float), np.array(p1, float)
    n = int(np.ceil(np.abs(p1 - p0).max())) * 2 + 1
    for t in np.linspace(0, 1, n):
        q = p0 + (p1 - p0) * t
        if r <= 0.5: v.set(*q, st)
        else:
            R = int(np.ceil(r))
            for a in range(-R, R + 1):
                for b in range(-R, R + 1):
                    for c in range(-R, R + 1):
                        if a * a + b * b + c * c <= r * r: v.set(q[0] + a, q[1] + b, q[2] + c, st)

def blob(v, cx, cy, cz, rx, ry, rz, st, seed=0, rough=.25, only_air=True):
    for x in range(int(-rx - 1), int(rx + 2)):
        for y in range(int(-ry - 1), int(ry + 2)):
            for z in range(int(-rz - 1), int(rz + 2)):
                d = (x / rx) ** 2 + (y / ry) ** 2 + (z / rz) ** 2
                if d < 1 - rough * float(rnd(x + int(cx), y + int(cy), z + int(cz), seed)):
                    X, Y, Z = int(round(cx + x)), int(round(cy + y)), int(round(cz + z))
                    if not only_air or v.isair(X, Y, Z): v.set(X, Y, Z, st)

def tree(v, x, y, z, h, log, leaf, seed=0, spread=4.5, branches=5, trunk=1):
    """Broad natural hero tree."""
    rs = np.random.RandomState(seed)
    leaf = leaf + '[persistent=true]'
    lean = rs.uniform(-.12, .12, 2)
    for i in range(h):
        for a in range(trunk):
            for b in range(trunk): v.set(x + a + lean[0] * i, y + i, z + b + lean[1] * i, log)
    if trunk > 1 or h > 9:
        for (a, b) in ((1, 0), (-1, 0), (0, 1), (0, -1)):
            for k in range(rs.randint(1, 3)): v.set(x + a * (trunk if a > 0 else 1), y + k, z + b * (trunk if b > 0 else 1), log)
    top = np.array([x + lean[0] * h, y + h, z + lean[1] * h])
    tips = [(top, spread * .62)]
    for i in range(branches):
        an = 2 * np.pi * (i + rs.uniform(-.25, .25)) / branches
        st = top - np.array([0, rs.uniform(1, h * .38), 0])
        e = st + np.array([np.cos(an) * spread * rs.uniform(.8, 1.15), rs.uniform(1.0, 3.2), np.sin(an) * spread * rs.uniform(.8, 1.15)])
        line(v, st, e, log); tips.append((e, spread * rs.uniform(.48, .68)))
    for e, r in tips: blob(v, e[0], e[1] + .8, e[2], r, r * .68, r, leaf, seed, .5)

def conifer(v, x, y, z, h, seed=0, log='spruce_log', leaf='spruce_leaves'):
    rs = np.random.RandomState(seed); leaf += '[persistent=true]'
    for i in range(h): v.set(x, y + i, z, log)
    r = max(2.0, h * .21)
    for i in range(h + 1, 2, -1):
        f = (h + 1 - i) / (h - 2)
        rr = f * r * (1.0 if (i % 3) else .62) + .35
        R = int(rr + 1)
        for a in range(-R, R + 1):
            for b in range(-R, R + 1):
                if a * a + b * b <= rr * rr + .3 * rs.rand() and v.isair(x + a, y + i, z + b): v.set(x + a, y + i, z + b, leaf)
