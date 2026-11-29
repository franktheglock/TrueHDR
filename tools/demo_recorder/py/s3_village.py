"""Scene 3 - moonlit lantern courtyard. Origin x=4000, ground y=70."""
import sys
from vox import *

OX, G = 4000, 70
v = Vox(OX - 105, 40, -105, OX + 105, 140, 105)
xx, zz = np.meshgrid(np.arange(-105, 106), np.arange(-105, 106)); X, Y, Z = v.grid()
r = np.hypot(xx, zz); n = fbm(xx / 24., 0 * xx, zz / 24., 4, 3)
h = 70 + sstep(44, 75, r) * (n - .3) * 26 + sstep(60, 95, r) * 6
h = h * (1 - sstep(92, 105, r)) + 42 * sstep(92, 105, r)
H = np.floor(h).astype(int); H3 = H[None]
v.mask(Y > H3, AIR); v.mask((Y > H3) & (Y <= 62), 'water'); v.mask(Y <= H3, 'stone')
v.mask((Y <= H3) & (Y > H3 - 4), 'dirt'); v.mask(Y == H3, 'grass_block'); v.mask((Y == H3) & (H3 < 63), 'sand')
def top(x, z): return H[int(z) + 105, int(x) + 105]
S = lambda x, y, z, st: v.set(OX + x, y, z, st)
F = lambda a, b, c, d, e, f, st: v.fill(OX + a, b, c, OX + d, e, f, st)

# ---------------------------------------------------------------- paving
def pave(x, y, z):
    lx = x - OX; q = np.hypot(lx, z)
    if abs(q - 11) < .6 or abs(q - 19.5) < .6: return 'polished_deepslate'
    a = np.arctan2(z, lx)
    if q < 19 and abs((a / (np.pi / 4)) - round(a / (np.pi / 4))) * q < .55 and q > 6: return 'polished_andesite'
    k = rnd(x, y, z, 12)
    return 'cobblestone' if k < .3 else 'stone_bricks' if k < .56 else 'andesite' if k < .72 else 'stone' if k < .84 else 'mossy_cobblestone' if k < .9 else 'cobbled_deepslate'
F(-30, G, -30, 30, G, 30, pave); F(-5, G, 30, 5, G, 62, pave); F(-3, G, -62, 3, G, -30, pave)
F(-30, G + 1, -30, 30, G + 40, 30, AIR)

# ---------------------------------------------------------------- timber-frame houses
def facing_map(side):  # unit vectors: along (u) and outward (o)
    return {'S': ((1, 0), (0, 1)), 'N': ((1, 0), (0, -1)), 'E': ((0, 1), (1, 0)), 'W': ((0, 1), (-1, 0))}[side]

def house(x0, z0, w, d, floors=2, axis='x', stone='stone_bricks', infill='white_terracotta', roof='spruce', beam='dark_oak_log', seed=0):
    """box [x0..x0+w-1]x[z0..z0+d-1], ridge along axis; upper floors jettied by one block."""
    rs = np.random.RandomState(seed)
    gh, fh = 5, 4
    sb = lambda x, y, z: [stone, stone, 'cobblestone', 'andesite', 'mossy_' + ('stone_bricks' if stone == 'stone_bricks' else 'cobblestone')][int(rnd(x, y, z, seed) * 4.99)]
    F(x0, G - 2, z0, x0 + w - 1, G + gh, z0 + d - 1, sb); F(x0 + 1, G + 1, z0 + 1, x0 + w - 2, G + gh - 1, z0 + d - 2, AIR)
    ax0, az0, ax1, az1 = x0 - 1, z0 - 1, x0 + w, z0 + d
    y0 = G + gh
    Yt = y0 + (floors - 1) * fh
    F(ax0, y0, az0, ax1, Yt, az1, infill); F(ax0 + 1, y0 + 1, az0 + 1, ax1 - 1, Yt - 1, az1 - 1, AIR)
    # floor beams
    for f in range(floors):
        y = y0 + f * fh
        F(ax0, y, az0, ax1, y, az1, 'oak_planks')
        for x in range(ax0, ax1 + 1): S(x, y, az0, beam + '[axis=x]'); S(x, y, az1, beam + '[axis=x]')
        for z in range(az0, az1 + 1): S(ax0, y, z, beam + '[axis=z]'); S(ax1, y, z, beam + '[axis=z]')
    # windows & posts
    def wallrun(fix, lo, hi, ax, out, yb, up):
        L = hi - lo
        posts = [lo + int(round(L * k / max(1, round(L / 4.)))) for k in range(max(1, round(L / 4.)) + 1)]
        for a, b in zip(posts, posts[1:]):
            m = (a + b) // 2
            lit = rs.rand() < .86
            for k in ((m, m + 1) if b - a > 4 else (m,)):
                for y in ((yb + 1, yb + 2) if not up else (yb + 1, yb + 2)):
                    P = (k, fix) if ax == 'x' else (fix, k)
                    S(P[0], y, P[1], 'yellow_stained_glass_pane' if not lit else 'orange_stained_glass' if rs.rand() < .12 else 'yellow_stained_glass')
                    Q = (k, fix - out) if ax == 'x' else (fix - out, k)
                    S(Q[0], y, Q[1], 'glowstone' if lit else 'dark_oak_planks')
                if up:
                    Bx = (k, fix + out) if ax == 'x' else (fix + out, k)
                    S(Bx[0], yb, Bx[1], 'flowering_azalea_leaves[persistent=true]' if rs.rand() < .5 else 'azalea_leaves[persistent=true]')
        if up:
            for p in posts: F(*((p, yb, fix, p, yb + fh - 1, fix) if ax == 'x' else (fix, yb, p, fix, yb + fh - 1, p)), beam)
    for f in range(floors - 1):
        y = y0 + f * fh + 1
        wallrun(az0, ax0, ax1, 'x', -1, y, True); wallrun(az1, ax0, ax1, 'x', 1, y, True)
        wallrun(ax0, az0, az1, 'z', -1, y, True); wallrun(ax1, az0, az1, 'z', 1, y, True)
    for (fix, ax, out, lo, hi) in ((z0, 'x', -1, x0, x0 + w - 1), (z0 + d - 1, 'x', 1, x0, x0 + w - 1), (x0, 'z', -1, z0, z0 + d - 1), (x0 + w - 1, 'z', 1, z0, z0 + d - 1)):
        wallrun(fix, lo, hi, ax, out, G + 1, False)
        for p in (lo, hi): F(*((p, G + 1, fix, p, G + gh - 1, fix) if ax == 'x' else (fix, G + 1, p, fix, G + gh - 1, p)), 'stone_bricks')
        m = (lo + hi) // 2   # door + lantern on every side
        D = (m, fix) if ax == 'x' else (fix, m)
        fac = {('x', -1): 'north', ('x', 1): 'south', ('z', -1): 'west', ('z', 1): 'east'}[(ax, out)]
        F(D[0], G + 1, D[1], D[0], G + 3, D[1], stone)
        S(D[0], G + 1, D[1], f'dark_oak_door[facing={fac},half=lower]'); S(D[0], G + 2, D[1], f'dark_oak_door[facing={fac},half=upper]')
        for s_ in (-1, 1):
            Lp = (m + s_, fix + out) if ax == 'x' else (fix + out, m + s_)
            S(Lp[0], G + 4, Lp[1], 'lantern[hanging=true]')
    # gable roof
    y = Yt + 1
    if axis == 'x':
        a, b = az0 - 1, az1 + 1; i = 0
        while a <= b:
            for x in range(ax0 - 1, ax1 + 2):
                if a == b: S(x, y + i, a, roof + '_planks' if roof != 'deepslate_tile' else 'deepslate_tiles')
                else: S(x, y + i, a, roof + '_stairs[facing=south]'); S(x, y + i, b, roof + '_stairs[facing=north]')
            for x in (ax0, ax1):
                if b - a > 1: F(x, y + i, a + 1, x, y + i, b - 1, infill)
            if b - a > 1: F(ax0 + 1, y + i, a + 1, ax1 - 1, y + i, a + 1, roof + '_planks' if roof != 'deepslate_tile' else 'deepslate_tiles'); F(ax0 + 1, y + i, b - 1, ax1 - 1, y + i, b - 1, roof + '_planks' if roof != 'deepslate_tile' else 'deepslate_tiles')
            if i == 2:
                mz = (a + b) // 2
                for x, s_ in ((ax0, 1), (ax1, -1)): F(x, y + 1, mz, x, y + 2, mz, 'yellow_stained_glass'); F(x + s_, y + 1, mz, x + s_, y + 2, mz, 'glowstone')
            a += 1; b -= 1; i += 1
    else:
        a, b = ax0 - 1, ax1 + 1; i = 0
        while a <= b:
            for z in range(az0 - 1, az1 + 2):
                if a == b: S(a, y + i, z, roof + '_planks' if roof != 'deepslate_tile' else 'deepslate_tiles')
                else: S(a, y + i, z, roof + '_stairs[facing=east]'); S(b, y + i, z, roof + '_stairs[facing=west]')
            for z in (az0, az1):
                if b - a > 1: F(a + 1, y + i, z, b - 1, y + i, z, infill)
            if b - a > 1: F(a + 1, y + i, az0 + 1, a + 1, y + i, az1 - 1, roof + '_planks' if roof != 'deepslate_tile' else 'deepslate_tiles'); F(b - 1, y + i, az0 + 1, b - 1, y + i, az1 - 1, roof + '_planks' if roof != 'deepslate_tile' else 'deepslate_tiles')
            if i == 2:
                mx = (a + b) // 2
                for z, s_ in ((az0, 1), (az1, -1)): F(mx, y + 1, z, mx, y + 2, z, 'yellow_stained_glass'); F(mx, y + 1, z + s_, mx, y + 2, z + s_, 'glowstone')
            a += 1; b -= 1; i += 1
    # chimney with smoke
    cx, cz = x0 + 2, z0 + 2
    F(cx, G + 6, cz, cx + 1, y + i + 1, cz + 1, 'bricks'); S(cx, y + i + 2, cz, 'campfire[lit=true]')

HW = [(-36, 14, 13, 11, 3, 'x', 'stone_bricks', 'white_terracotta', 'spruce'), (-35, -2, 11, 12, 2, 'z', 'cobblestone', 'calcite', 'deepslate_tile'),
      (-36, -19, 13, 13, 3, 'x', 'stone_bricks', 'white_terracotta', 'dark_oak'), (-21, -36, 12, 11, 2, 'z', 'stone_bricks', 'calcite', 'spruce'),
      (24, -36, 12, 13, 2, 'x', 'stone_bricks', 'calcite', 'deepslate_tile'), (24, -19, 12, 13, 3, 'z', 'stone_bricks', 'white_terracotta', 'spruce'),
      (24, 14, 13, 11, 3, 'x', 'cobblestone', 'calcite', 'dark_oak'), (-21, 25, 13, 11, 2, 'z', 'stone_bricks', 'white_terracotta', 'deepslate_tile'),
      (9, 25, 13, 11, 3, 'z', 'stone_bricks', 'calcite', 'spruce'), (-36, 29, 11, 10, 2, 'x', 'stone_bricks', 'calcite', 'spruce'), (25, 29, 11, 10, 2, 'x', 'cobblestone', 'white_terracotta', 'spruce'),
      (-36, -36, 11, 11, 2, 'x', 'cobblestone', 'white_terracotta', 'dark_oak')]
for i, a in enumerate(HW): house(*a, seed=i + 40)

# ---------------------------------------------------------------- clock tower / chapel to the north
TX, TZ, w = 9, -37, 9
def tw(x, y, z): return ['stone_bricks', 'stone_bricks', 'stone_bricks', 'cracked_stone_bricks', 'andesite', 'polished_andesite'][int(rnd(x, y, z, 61) * 5.99)]
F(TX - 5, G, TZ - 5, TX + 5, G + 6, TZ + 5, tw); F(TX - 4, G, TZ - 4, TX + 4, G + 34, TZ + 4, tw)
for sx in (-4, 4):
    for sz in (-4, 4): F(TX + sx, G, TZ + sz, TX + sx, G + 36, TZ + sz, 'polished_deepslate')
for y in (G + 12, G + 22, G + 34): F(TX - 5, y, TZ - 5, TX + 5, y, TZ + 5, 'polished_deepslate')
for s_ in (1, -1):
    for dy in range(8):
        for dx in (-1, 0, 1):
            if dy > 6 and dx: continue
            col = ['orange', 'yellow', 'red', 'light_blue'][(dy + dx) % 4]
            S(TX + dx, G + 13 + dy, TZ + 4 * s_, col + '_stained_glass'); S(TX + dx, G + 13 + dy, TZ + 3 * s_, 'sea_lantern')
            S(TX + 4 * s_, G + 13 + dy, TZ + dx, col + '_stained_glass'); S(TX + 3 * s_, G + 13 + dy, TZ + dx, 'sea_lantern')
for y in range(G + 23, G + 34):      # clock faces
    for x in range(-4, 5):
        q = np.hypot(x, y - (G + 28))
        st = 'gold_block' if 3.5 < q <= 4.4 else 'ochre_froglight' if q <= 3.5 else None
        if st:
            for s_ in (1, -1): S(TX + x, y, TZ + 4 * s_, st); S(TX + 4 * s_, y, TZ + x, st)
for dx, dy in ((0, 0), (0, 1), (0, 2), (1, 0), (2, -1)):
    for s_ in (1, -1): S(TX + dx, G + 28 + dy, TZ + 4 * s_, 'polished_deepslate'); S(TX + 4 * s_, G + 28 + dy, TZ + dx, 'polished_deepslate')
F(TX - 4, G + 35, TZ - 4, TX + 4, G + 40, TZ + 4, AIR)
for sx in (-4, 0, 4):
    for sz in (-4, 0, 4):
        if sx or sz: F(TX + sx, G + 35, TZ + sz, TX + sx, G + 40, TZ + sz, 'polished_deepslate')
F(TX - 1, G + 35, TZ - 1, TX + 1, G + 35, TZ + 1, 'gold_block'); F(TX - 1, G + 36, TZ - 1, TX + 1, G + 37, TZ + 1, 'glowstone'); S(TX, G + 40, TZ, 'bell[attachment=ceiling]')
for i in range(6):
    F(TX - 5 + i, G + 41 + 2 * i, TZ - 5 + i, TX + 5 - i, G + 42 + 2 * i, TZ + 5 - i, 'oxidized_cut_copper' if i % 2 else 'weathered_cut_copper')
F(TX, G + 53, TZ, TX, G + 54, TZ, 'gold_block'); S(TX, G + 55, TZ, 'lightning_rod')
F(-5, G + 1, TZ + 6, 5, G + 40, TZ + 9, AIR)

# ---------------------------------------------------------------- gatehouse (south entrance)
def gw(x, y, z): return ['stone_bricks', 'cobblestone', 'stone_bricks', 'mossy_stone_bricks'][int(rnd(x, y, z, 71) * 3.99)]
F(-9, G, 37, -5, G + 14, 43, gw); F(5, G, 37, 9, G + 14, 43, gw); F(-5, G + 8, 37, 5, G + 12, 43, gw)
for x in range(-4, 5):
    for y in range(G + 1, G + 10):
        if y < G + 6 or np.hypot(x, y - (G + 5)) < 4.6: F(x, y, 37, x, y, 43, AIR)
for x in range(-9, 10, 2):
    for z in (37, 43): S(x, G + 13 if abs(x) < 5 else G + 15, z, 'stone_bricks')
for x in (-6, 6):                    # wall brackets: timber arm out of the masonry -> chain -> lantern
    for z in (36, 44): S(x, G + 7, z, 'stripped_dark_oak_log[axis=z]'); S(x, G + 6, z, 'iron_chain[axis=y]'); S(x, G + 5, z, 'lantern[hanging=true]')
for z in (38, 40, 42): F(0, G + 8, z, 0, G + 9, z, 'iron_chain[axis=y]'); S(0, G + 7, z, 'lantern[hanging=true]')
for x in range(-40, 41):
    if 9 < abs(x): F(x, G, 41, x, G + 4, 42, gw)

# ---------------------------------------------------------------- fountain
def oct_(x, z): return max(abs(x), abs(z), (abs(x) + abs(z)) * .7071)
for x in range(-8, 9):
    for z in range(-8, 9):
        q = oct_(x, z)
        if q <= 7.4:
            S(x, G - 2, z, 'deepslate_tiles'); S(x, G - 1, z, 'prismarine_bricks' if (x + z) % 3 else 'dark_prismarine')
            S(x, G, z, 'water'); S(x, G + 1, z, AIR)
        if 6.4 < q <= 7.4: S(x, G, z, 'polished_deepslate'); S(x, G + 1, z, 'polished_deepslate')
        if q <= 6.4: S(x, G + 1, z, 'water')
        if q <= 2.2: F(x, G, z, x, G + 2, z, 'polished_deepslate')
        if 2.2 < q <= 3.0: S(x, G + 2, z, 'polished_deepslate_slab')
for sx, sz in ((7, 0), (-7, 0), (0, 7), (0, -7), (5, 5), (-5, 5), (5, -5), (-5, -5)):
    S(sx, G + 2, sz, 'polished_deepslate_wall'); S(sx, G + 3, sz, 'soul_lantern')
for sx, sz in ((4, 0), (-4, 0), (0, 4), (0, -4)): S(sx, G, sz, 'sea_lantern')
F(-1, G + 3, -1, 1, G + 5, 1, 'smooth_quartz'); F(0, G + 3, 0, 0, G + 5, 0, 'quartz_pillar')
for sx, sz in ((1, 1), (-1, 1), (1, -1), (-1, -1)): F(sx, G + 3, sz, sx, G + 5, sz, AIR)
for x in range(-4, 5):
    for z in range(-4, 5):
        q = oct_(x, z)
        if q <= 3.3: S(x, G + 6, z, 'smooth_quartz' if q > 2.2 else 'quartz_bricks')
        if 2.6 < q <= 4.0: S(x, G + 7, z, 'quartz_bricks')
        elif q <= 2.6: S(x, G + 7, z, 'water')
for sx, sz in ((1, 0), (-1, 0), (0, 1), (0, -1)):
    S(sx * 4, G + 7, sz * 4, 'water[level=1]'); F(sx * 5, G + 2, sz * 5, sx * 5, G + 7, sz * 5, 'water[level=8]')
    S(sx * 2, G + 8, sz * 2, 'soul_lantern') if False else None
F(0, G + 7, 0, 0, G + 9, 0, 'quartz_pillar'); S(0, G + 10, 0, 'gold_block'); S(0, G + 11, 0, 'sea_lantern'); S(0, G + 12, 0, 'gold_block'); S(0, G + 13, 0, 'lightning_rod')
for sx, sz in ((2, 2), (-2, 2), (2, -2), (-2, -2)): S(sx, G + 5, sz, 'soul_lantern[hanging=true]')

for x in (-3, 3): F(x, G + 1, 0, x, G + 1, 0, 'water') if abs(x) < 6 else None

# ---------------------------------------------------------------- smithy (east) open forge
F(19, G + 1, -5, 30, G + 12, 7, AIR); F(18, G, -6, 30, G, 8, 'polished_deepslate')
for x, z in ((19, -5), (19, 7), (19, 1), (30, -5), (30, 7)): F(x, G + 1, z, x, G + 6, z, 'stripped_dark_oak_log')
F(31, G + 1, -6, 31, G + 8, 8, 'bricks')
for i in range(8): F(18 + i * 2, G + 7 + i // 1 if False else G + 7 + i, -7, 19 + i * 2, G + 7 + i, 9, 'dark_oak_planks') if i < 7 else None
F(20, G + 6, -5, 30, G + 6, -5, 'stripped_dark_oak_log[axis=x]'); F(20, G + 6, 7, 30, G + 6, 7, 'stripped_dark_oak_log[axis=x]')
F(27, G + 1, -2, 30, G + 5, 4, 'bricks'); F(27, G + 2, -1, 29, G + 4, 3, AIR); F(27, G + 1, -1, 29, G + 1, 3, 'lava'); F(26, G + 1, -2, 26, G + 1, 4, 'polished_blackstone_bricks'); F(28, G + 6, 0, 30, G + 18, 2, 'bricks'); S(29, G + 19, 1, 'campfire[lit=true]'); F(29, G + 2, 1, 29, G + 2, 1, AIR)
F(30, G + 2, -1, 30, G + 4, 3, 'magma_block')
S(22, G + 1, 1, 'anvil[facing=north]'); S(23, G + 1, -3, 'smithing_table'); S(24, G + 1, -3, 'grindstone[face=floor]'); S(25, G + 1, -3, 'blast_furnace[facing=west,lit=true]'); S(22, G + 1, 5, 'water_cauldron[level=3]'); S(24, G + 1, 5, 'barrel'); S(25, G + 1, 5, 'iron_block'); S(25, G + 2, 5, 'copper_block'); S(26, G + 1, 5, 'gold_block')
for z in (-3, 1, 5): F(21, G + 6, z, 21, G + 7, z, 'iron_chain[axis=y]'); S(21, G + 5, z, 'lantern[hanging=true]')

# ---------------------------------------------------------------- market stalls, trees, benches
def stall(x, z, c, d=1):
    for a in (0, 5):
        for b in (0, 3): F(x + a, G + 1, z + b, x + a, G + 3, z + b, 'spruce_fence')
    for a in range(-1, 7):
        for b in range(-1, 5): S(x + a, G + 4 + (1 if 0 < b < 3 else 0), z + b, (c if a % 2 else 'white') + '_wool')
    F(x + 1, G + 1, z + (3 if d > 0 else 0), x + 4, G + 1, z + (3 if d > 0 else 0), 'spruce_planks')
    for a, st in ((1, 'jack_o_lantern[facing=%s]' % ('south' if d > 0 else 'north')), (2, 'melon'), (3, 'hay_block'), (4, 'pumpkin')): S(x + a, G + 2, z + (3 if d > 0 else 0), st)
    S(x + 1, G + 4, z + 2, 'lantern[hanging=true]'); S(x + 4, G + 4, z + 1, 'lantern[hanging=true]')
    S(x + 2, G + 1, z + 1, 'barrel'); S(x + 3, G + 1, z + 1, 'barrel')
stall(-18, 13, 'red', -1); stall(-18, -17, 'orange', 1); stall(11, -17, 'red', 1); stall(12, 14, 'yellow', -1)
for (x, z, kind) in ((-12, 7, 0), (12, 9, 0), (-12, -9, 0), (13, -9, 0)):
    F(x - 1, G + 1, z - 1, x + 1, G + 1, z + 1, 'stone_bricks'); S(x, G + 1, z, 'grass_block')
    tree(v, OX + x, G + 2, z, 6, 'oak_log', 'oak_leaves', x * 7 + z + 99, 3.6, 0); blob(v, OX + x, G + 9, z, 3.4, 2.4, 3.4, 'oak_leaves[persistent=true]', 5, .5)
    for dx, dz in ((2, 1), (-2, 1), (1, -2), (-1, 2)):
        y = G + 9
        while y > G + 4 and v.isair(OX + x + dx, y, z + dz): y -= 1
        for yy in range(G + 9, G + 4, -1):
            if v.isair(OX + x + dx, yy, z + dz) and not v.isair(OX + x + dx, yy + 1, z + dz):
                line(v, (OX + x, yy + 1, z), (OX + x + dx, yy + 1, z + dz), 'oak_wood')   # a real branch back to the trunk
                S(x + dx, yy, z + dz, 'lantern[hanging=true]'); break
for x, z in ((-9, 16), (9, -16), (-20, 4), (-20, -5), (-6, 22), (6, 22), (-6, -22), (6, -22), (-5, 32), (5, 32)):
    S(x, G + 1, z, 'polished_deepslate'); F(x, G + 2, z, x, G + 3, z, 'polished_deepslate_wall'); S(x, G + 4, z, 'polished_deepslate_wall'); S(x, G + 5, z, 'lantern')
for x, z, f in ((-9, 2, 'east'), (-9, -2, 'east'), (2, 9, 'north'), (-2, 9, 'north'), (2, -9, 'south'), (-2, -9, 'south')): S(x, G + 1, z, f'spruce_stairs[facing={f}]')
for x, z in ((-22, 12), (-23, 12), (-22, 10), (22, 10), (21, 11), (-22, -14), (7, 23), (8, 23)): S(x, G + 1, z, 'barrel[facing=up]')

# ---------------------------------------------------------------- timber lantern frames: posts -> beams -> chains -> lanterns
BEAM, POST, PLY = 'stripped_dark_oak_log', 'dark_oak_log[axis=y]', G + 8
def post(x, z, y):
    for yy in range(G + 1, y): assert v.isair(OX + x, yy, z) or 'leaves' in v.get(OX + x, yy, z), ('post blocked', x, yy, z, v.get(OX + x, yy, z))
    S(x, G + 1, z, 'polished_deepslate'); F(x, G + 2, z, x, y - 1, z, POST)
def brace(x, y, z, dx, dz):          # knee brace beside a post / wall, heavy side towards it
    S(x + dx, y - 1, z + dz, 'dark_oak_stairs[half=top,facing=%s]' % {(1, 0): 'west', (-1, 0): 'east', (0, 1): 'north', (0, -1): 'south'}[(dx, dz)])
def drop(x, y, z, n):                # n chain links straight down from the beam at y, lantern on the last one
    if not all(v.isair(OX + x, y - 1 - k, z) for k in range(n + 2)): return
    for k in range(n): S(x, y - 1 - k, z, 'iron_chain[axis=y]')
    S(x, y - 1 - n, z, 'lantern[hanging=true]')
COLZ = (-22, -10, 0, 10, 22)
for x in (-17, 17):                  # colonnades along both sides of the square
    F(x, PLY, -23, x, PLY, 23, BEAM + '[axis=z]')
    for z in COLZ: post(x, z, PLY); brace(x, PLY, z, 0, 1); brace(x, PLY, z, 0, -1)
for z, x1, px in ((-13, 23, (-6, 6)), (-22, 18, (-9, 9))):   # cross beams; z=-13 is let into the house walls
    F(-x1, PLY, z, x1, PLY, z, BEAM + '[axis=x]')
    for x in px: post(x, z, PLY); brace(x, PLY, z, 1, 0); brace(x, PLY, z, -1, 0)
    if x1 == 23: brace(-23, PLY, z, 1, 0); brace(23, PLY, z, -1, 0)
    for x in range(-x1 + 3, x1 - 2, 3):
        if min(abs(x - q) for q in (*px, -17, 17)) > 1: drop(x, PLY, z, 1 + (abs(x) // 3) % 3)
for x in (-17, 17):
    for z in range(-19, 20, 3):
        if min(abs(z - q) for q in (*COLZ, -13)) > 1: drop(x, PLY, z, 1 + (abs(z) // 3) % 2)
for x in (-8, 8):                    # slim two-armed fence lamp posts on the south side (clear of the camera path)
    y = G + 5; post(x, 13, G + 2); F(x, G + 2, 13, x, y, 13, 'dark_oak_fence'); F(x - 2, y, 13, x + 2, y, 13, 'dark_oak_fence')
    for d in (-2, 2): drop(x + d, y, 13, 1)

# ---------------------------------------------------------------- surrounding woodland
rs = np.random.RandomState(8); used = []
for i in range(5000):
    x, z = rs.randint(-92, 93, 2)
    if len(used) > 210 or (abs(x) < 42 and abs(z) < 46) or (abs(x) < 8): continue
    y = top(x, z)
    if v.get(OX + x, y, z) != 'grass_block' or any((x - a) ** 2 + (z - b) ** 2 < 20 for a, b in used): continue
    used.append((x, z)); conifer(v, OX + x, y + 1, z, rs.randint(11, 22), i)
for z in range(-60, 70):
    for x in range(-60, 61):
        y = top(x, z)
        if v.get(OX + x, y, z) == 'grass_block' and v.isair(OX + x, y + 1, z) and rs.rand() < .3: v.set(OX + x, y + 1, z, 'short_grass')
v.dump(sys.argv[1]); print('s3 ok')
