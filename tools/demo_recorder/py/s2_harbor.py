"""Scene 2 - golden-hour lighthouse & harbour. Sun sets towards -X. Origin x=2000."""
import sys
from vox import *

OX = 2000
v = Vox(OX - 150, 36, -130, OX + 110, 138, 130)
xx, zz = np.meshgrid(np.arange(v.o[0], v.hi[0] + 1) - OX, np.arange(v.o[2], v.hi[2] + 1))
X, Y, Z = v.grid()
n1 = fbm(xx / 18., 0 * xx, zz / 18., 4, 1); n2 = fbm(xx / 7., 0 * xx, zz / 7., 3, 2); ridge = 1 - np.abs(fbm(xx / 16., 0 * xx, zz / 16., 4, 9) * 2 - 1)

def isl(cx, cz, rx, rz, peak, pw=1.0):
    q = np.hypot((xx - cx) / rx, (zz - cz) / rz) + (n1 - .5) * .75
    return np.where(q < 1, 62 + peak * np.clip(1 - q, 0, 1) ** pw + (n2 - .5) * 4 * np.clip(1 - q, 0, .35) / .35, 62 - (q - 1) * 34)
h = np.full(xx.shape, 40.)
h = np.maximum(h, isl(-18, -30, 34, 27, 19, .55))      # lighthouse headland
h = np.maximum(h, isl(22, -62, 60, 34, 34, .9))        # mainland shoulder behind/right
h = np.maximum(h, isl(-44, -22, 13, 10, 8, .5))        # rock skirt
for cx, cz, r_, p_ in ((-84, 46, 9, 26), (-98, 33, 6, 17), (-70, 60, 5, 11), (-118, -64, 12, 30), (-104, -78, 8, 17), (-62, -52, 7, 10)):
    h = np.maximum(h, isl(cx, cz, r_, r_, p_, .42))    # sea stacks
H = np.floor(h).astype(int); H3 = H[None]
v.mask(Y <= H3, 'stone'); v.mask(Y > H3, AIR); v.mask((Y > H3) & (Y <= 62), 'water')
slope = np.maximum(np.abs(np.gradient(h, axis=0)), np.abs(np.gradient(h, axis=1)))[None]
land = H3 >= 63
v.mix((Y <= H3) & (Y > H3 - 14) & (Y > 55), [(4, 'stone'), (2, 'andesite'), (1.4, 'cobblestone'), (1.2, 'tuff'), (1.2, 'deepslate'), (2, 'stone')], 6, 3)
v.mask((Y <= H3) & (Y <= 64) & (Y > H3 - 3) & land & (slope < .6), 'sand')
g = land & (slope < 1.15) & (H3 > 65)
v.mask((Y <= H3) & (Y > H3 - 3) & g, 'dirt'); v.mask((Y == H3) & g, 'grass_block')
v.mix((Y <= H3) & (Y > H3 - 3) & (H3 < 63) , [(3, 'sand'), (1.5, 'gravel'), (1, 'stone')], 8, 4)
v.mix((Y == H3) & land & (H3 <= 65), [(3, 'mossy_cobblestone'), (3, 'stone'), (2, 'cobblestone')], 4, 6)
def top(x, z): return H[z - v.o[2], x - v.o[0]]

# ------------------------------------------------------------ lighthouse
LX, LZ = OX - 20, -30
base = 77
for y in range(58, base): disc(v, LX, y, LZ, 12.5 + (base - y) * .12, lambda x, y, z: ['stone_bricks', 'stone_bricks', 'cobblestone', 'mossy_stone_bricks', 'andesite'][int(rnd(x, y, z, 1) * 4.99)])
for y in range(base, 125): disc(v, LX, y, LZ, 13, AIR)
disc(v, LX, base - 1, LZ, 12.5, lambda x, y, z: 'polished_andesite' if int(np.hypot(x - LX, z - LZ)) % 4 == 0 else 'stone_bricks')
for k in range(64):
    a = 2 * np.pi * k / 64
    x, z = round(LX + 12 * np.cos(a)), round(LZ + 12 * np.sin(a))
    v.set(x, base, z, 'stone_brick_wall')
    if k % 8 == 0: v.set(x, base + 1, z, 'stone_brick_wall'); v.set(x, base + 2, z, 'lantern')
HT = 38
for i in range(HT):
    y = base + i; rr = 6.6 - 2.1 * (i / HT)
    if i < 6: st = lambda x, y, z: ['deepslate_bricks', 'polished_deepslate', 'stone_bricks'][int(rnd(x, y, z, 2) * 2.99)]; rr += .9 - i * .13
    else:
        band = ((i - 6) // 8) % 2
        st = (lambda x, y, z: 'smooth_quartz' if rnd(x, y, z, 3) < .7 else 'quartz_bricks') if band == 0 else (lambda x, y, z: 'red_concrete' if rnd(x, y, z, 3) < .62 else 'red_terracotta')
    disc(v, LX, y, LZ, rr, st, rr - 1.7)
for i, a in ((9, 0.2), (15, 1.9), (21, 3.5), (27, 5.2), (12, 2.6), (19, .9), (25, 2.4), (33, .4), (33, 2.0), (33, 3.6), (30, 1.2)):   # lit slit windows
    rr = 6.6 - 2.1 * (i / HT)
    for dy in (0, 1, 2):
        x, z = LX + (rr - .6) * np.cos(a), LZ + (rr - .6) * np.sin(a)
        v.set(x, base + i + dy, z, 'glowstone' if dy < 3 else 'smooth_quartz')
        v.set(LX + (rr + .35) * np.cos(a), base + i + dy, LZ + (rr + .35) * np.sin(a), 'orange_stained_glass')
v.fill(LX + 5, base, LZ - 1, LX + 8, base + 3, LZ + 1, 'deepslate_bricks'); v.fill(LX + 8, base, LZ, LX + 8, base + 1, LZ, 'dark_oak_planks'); v.set(LX + 9, base + 4, LZ, 'stripped_dark_oak_log[axis=x]'); v.set(LX + 8, base + 4, LZ, 'stripped_dark_oak_log[axis=x]'); v.set(LX + 9, base + 3, LZ, 'lantern[hanging=true]')
T = base + HT
for y, r1, st in ((T, 5.6, 'polished_deepslate'), (T + 1, 6.6, 'smooth_quartz'), (T + 2, 7.4, 'polished_deepslate')): disc(v, LX, y, LZ, r1, st)
for k in range(48):
    a = 2 * np.pi * k / 48; v.set(LX + 7 * np.cos(a), T + 3, LZ + 7 * np.sin(a), 'iron_bars')
    if k % 6 == 0: v.set(LX + 7 * np.cos(a), T + 3, LZ + 7 * np.sin(a), 'polished_deepslate_wall'); v.set(LX + 7 * np.cos(a), T + 4, LZ + 7 * np.sin(a), 'lantern')
for y in range(T + 3, T + 10):   # lantern room
    for x in range(-5, 6):
        for z in range(-5, 6):
            q = np.hypot(x, z)
            if 3.6 < q <= 4.5:
                mull = abs(x) == 0 or abs(z) == 0 or (abs(x) == abs(z))
                v.set(LX + x, y, LZ + z, 'polished_deepslate' if y in (T + 3,) else ('cut_copper' if mull else 'glass'))
            elif q <= 3.6: v.set(LX + x, y, LZ + z, AIR)
disc(v, LX, T + 3, LZ, 3.6, 'cut_copper')
for y in range(T + 4, T + 9): disc(v, LX, y, LZ, 2.2 if T + 4 < y < T + 8 else 1.3, 'sea_lantern' if (y - T) in (5, 6, 7) else 'glowstone')
for i in range(6): disc(v, LX, T + 10 + i, LZ, 5.6 - i, 'cut_copper' if i % 2 == 0 else 'copper_block')
v.fill(LX, T + 16, LZ, LX, T + 17, LZ, 'gold_block'); v.set(LX, T + 18, LZ, 'lightning_rod')

# ------------------------------------------------------------ keeper's cottage + path
def cottage(x0, y0, z0, w, d, wallst, roof, h_=5):
    v.fill(x0 - 1, 60, z0 - 1, x0 + w, y0 - 1, z0 + d, 'stone_bricks')
    v.fill(x0 - 1, y0, z0 - 1, x0 + w, y0 + 14, z0 + d, AIR)
    v.fill(x0, y0, z0, x0 + w - 1, y0 + h_ - 1, z0 + d - 1, wallst); v.fill(x0 + 1, y0, z0 + 1, x0 + w - 2, y0 + h_ - 1, z0 + d - 2, AIR)
    v.fill(x0, y0, z0, x0 + w - 1, y0, z0 + d - 1, 'stone_bricks')
    for cx in (x0, x0 + w - 1):
        for cz in (z0, z0 + d - 1): v.fill(cx, y0, cz, cx, y0 + h_ - 1, cz, 'stripped_spruce_log')
    for k in range(2, w - 2, 3):
        for zz_ in (z0, z0 + d - 1): v.fill(x0 + k, y0 + 2, zz_, x0 + k, y0 + 3, zz_, 'yellow_stained_glass'); v.fill(x0 + k, y0 + 2, zz_ + (1 if zz_ == z0 else -1), x0 + k, y0 + 3, zz_ + (1 if zz_ == z0 else -1), 'glowstone')
    for k in range(2, d - 2, 3):
        for xx_ in (x0, x0 + w - 1): v.fill(xx_, y0 + 2, z0 + k, xx_, y0 + 3, z0 + k, 'yellow_stained_glass'); s_ = 1 if xx_ == x0 else -1; v.fill(xx_ + s_, y0 + 2, z0 + k, xx_ + s_, y0 + 3, z0 + k, 'glowstone')
    half = (d + 2) // 2
    for i in range(half + 1):
        y = y0 + h_ + i; a, b = z0 - 1 + i, z0 + d - i
        if a > b: break
        for x in range(x0 - 1, x0 + w + 1):
            if a == b: v.set(x, y, a, roof.replace('_stairs', '_slab') if 'planks' not in roof else roof)
            else: v.set(x, y, a, roof + '[facing=south]'); v.set(x, y, b, roof + '[facing=north]')
        for x in (x0, x0 + w - 1):
            if b - a > 1: v.fill(x, y, a + 1, x, y, b - 1, wallst)
    v.fill(x0 + w - 2, y0 + h_, z0 + d // 2 + 1, x0 + w - 2, y0 + h_ + half + 3, z0 + d // 2 + 1, 'bricks'); v.set(x0 + w - 2, y0 + h_ + half + 4, z0 + d // 2 + 1, 'campfire[lit=true]')
cottage(OX + 2, 76, -42, 12, 8, 'white_terracotta', 'spruce_stairs')
cottage(OX + 6, 70, -20, 10, 8, 'calcite', 'deepslate_tile_stairs')
cottage(OX + 26, 74, -34, 11, 9, 'white_terracotta', 'spruce_stairs')
cottage(OX + 30, 66, -14, 9, 7, 'calcite', 'spruce_stairs', 4)

# ------------------------------------------------------------ docks (z>0 side) and quay
def plank(x, y, z): return 'spruce_planks' if rnd(x, 0, 0, 5) < .55 else ('oak_planks' if rnd(x, 0, 0, 6) < .5 else 'stripped_spruce_log[axis=z]')
def dock(x0, z0, x1, z1, along):
    for x in range(x0, x1 + 1):
        for z in range(z0, z1 + 1): v.set(x, 64, z, plank(x if along == 'x' else z, 0, 0)); [v.set(x, yy, z, AIR) for yy in range(65, 70)]
    L = range(x0, x1 + 1, 5) if along == 'x' else range(z0, z1 + 1, 5)
    for i, k in enumerate(L):
        for e in (0, 1):
            x, z = (k, (z0, z1)[e]) if along == 'x' else ((x0, x1)[e], k)
            v.fill(x, 42, z, x, 65, z, 'spruce_log'); v.set(x, 66, z, 'spruce_fence')
            if (i + e) % 2 == 0: v.fill(x, 66, z, x, 67, z, 'spruce_fence'); v.set(x, 68, z, 'lantern')
v.fill(OX - 8, 58, -6, OX + 44, 64, 2, lambda x, y, z: 'polished_andesite' if y == 64 and (x + z) % 5 == 0 else ['stone_bricks', 'cobblestone', 'stone_bricks', 'mossy_stone_bricks'][int(rnd(x, y, z, 7) * 3.99)])
v.fill(OX - 8, 65, -6, OX + 44, 75, 2, AIR)
for x in range(OX - 8, OX + 45, 8): v.fill(x, 65, 2, x, 67, 2, 'stone_brick_wall'); v.set(x, 68, 2, 'lantern')
dock(OX - 6, 3, OX - 3, 34, 'z'); dock(OX - 26, 31, OX + 4, 34, 'x'); dock(OX + 28, 3, OX + 31, 26, 'z')
for (x, z, st) in ((-5, 8, 'barrel[facing=up]'), (-5, 9, 'barrel[facing=up]'), (-4, 8, 'spruce_planks'), (-3, 15, 'barrel[facing=up]'), (0, 32, 'barrel[facing=up]'), (1, 32, 'hay_block'), (1, 33, 'barrel[facing=up]'), (-20, 32, 'barrel[facing=up]'), (-19, 32, 'composter'), (29, 12, 'barrel[facing=up]'), (30, 12, 'hay_block')): v.set(OX + x, 65, z, st)
for x in (4, 6, 9, 14, 18): v.set(OX + x, 65, -3, 'barrel[facing=up]'); v.set(OX + x + 1, 65, -3, 'spruce_planks')

# ------------------------------------------------------------ sailing ship, along x
def ship(cx, cz, L=27, W=4.2, mast=24, flip=1):
    wl = 62
    for x in range(-L // 2 - 2, L // 2 + 3):
        t = x / (L / 2.)
        for y in range(-3, 6):
            sheer = 1.6 * t * t
            prof = W * (1 - max(0, abs(t) - .25) ** 2 * 1.25) * (1 - .05 * max(0, 1 - y) ** 1.6)
            if t > 0: prof *= max(0, 1 - max(0, t - .35) ** 1.7 * 1.7 + y * .03)
            if abs(t) > 1.02 or prof <= .3: continue
            topy = 2 + round(sheer)
            for z in range(-6, 7):
                edge = abs(z) <= prof
                if not edge or y > topy + 1: continue
                hull = abs(z) > prof - 1.15 or y == -3 or abs(t) > .95
                X_, Y_, Z_ = cx + flip * x, wl + y, cz + z
                if y == topy + 1: v.set(X_, Y_, Z_, 'spruce_planks' if hull else AIR)
                elif hull: v.set(X_, Y_, Z_, 'dark_oak_planks' if y < 1 else ('oak_planks' if y == 1 else 'spruce_planks'))
                elif y == topy: v.set(X_, Y_, Z_, 'oak_planks')
                else: v.set(X_, Y_, Z_, AIR if y < topy else 'oak_planks')
                if y == topy + 1 and not hull:
                    for k in range(1, 5): v.set(X_, Y_ + k, Z_, AIR)
    for mx, mh in ((-5, mast - 4), (4, mast)):
        x = cx + flip * mx
        v.fill(x, wl + 2, cz, x, wl + mh, cz, 'stripped_spruce_log')
        for sy, sh, sw in ((5, 8, 7), (14, 6, 5)):
            if wl + sy + sh > wl + mh: sh = mh - sy
            v.fill(x, wl + sy + sh, cz - sw, x, wl + sy + sh, cz + sw, 'stripped_spruce_log[axis=z]')
            for k in range(sh):
                bulge = flip * (2 if 1 < k < sh - 1 else 1)
                ww = sw - (1 if k < 2 else 0)
                v.fill(x + bulge, wl + sy + k, cz - ww, x + bulge, wl + sy + k, cz + ww, 'white_wool' if (k % 4) else 'orange_terracotta')
        v.set(x, wl + mh + 1, cz, 'lantern')
    line(v, (cx + flip * (L // 2), wl + 4, cz), (cx + flip * (L // 2 + 7), wl + 8, cz), 'stripped_spruce_log[axis=x]')
    x = cx - flip * (L // 2 - 2)
    v.fill(x - 1, wl + 4, cz - 2, x + 1, wl + 6, cz + 2, 'spruce_planks'); v.fill(x - flip * 2, wl + 5, cz - 1, x - flip * 2, wl + 5, cz + 1, 'yellow_stained_glass'); v.fill(x - flip, wl + 5, cz - 1, x - flip, wl + 5, cz + 1, 'glowstone')
    for z in (-3, 3): v.set(x, wl + 6, cz + z, 'spruce_fence'); v.set(x, wl + 7, cz + z, 'lantern')
ship(OX - 16, 41, 27, 4.2, 24, -1)
ship(OX + 74, 70, 21, 3.4, 18, -1)
def rowboat(cx, cz):
    for x in range(-3, 4):
        w = 1 if abs(x) < 3 else 0
        for z in range(-w - 1, w + 2):
            if abs(z) == w + 1 or abs(x) == 3: v.set(cx + x, 63, cz + z, 'spruce_slab') ; v.set(cx + x, 62, cz + z, 'spruce_planks')
            else: v.set(cx + x, 62, cz + z, 'oak_slab')
    if v.get(cx + 2, 63, cz):
        if v.get(cx + 2, 63, cz) in (AIR, 'water'): v.set(cx + 2, 63, cz, 'spruce_planks')
        v.set(cx + 2, 64, cz, 'lantern')
rowboat(OX + 10, 16); rowboat(OX - 36, 12)

# ------------------------------------------------------------ vegetation
rs = np.random.RandomState(2); used = []
for i in range(5000):
    x, z = rs.randint(OX - 46, OX + 96), rs.randint(-98, 20)
    if len(used) > 110 or np.hypot(x - LX, z - LZ) < 18 or (OX - 2 < x < OX + 46 and -48 < z < 6): continue
    y = top(x, z)
    if v.get(x, y, z) != 'grass_block' or any((x - a) ** 2 + (z - b) ** 2 < 22 for a, b in used): continue
    used.append((x, z))
    if rs.rand() < .55: conifer(v, x, y + 1, z, rs.randint(9, 15), i)
    else: tree(v, x, y + 1, z, rs.randint(5, 8), 'oak_log', 'oak_leaves', i, 3.6, 5)
for z in range(-100, 20):
    for x in range(OX - 50, OX + 100):
        y = top(x, z)
        if v.get(x, y, z) == 'grass_block' and v.isair(x, y + 1, z):
            k = rs.rand()
            if k < .4: v.set(x, y + 1, z, 'short_grass')
            elif k < .46: v.set(x, y + 1, z, ['poppy', 'oxeye_daisy', 'dandelion', 'orange_tulip'][rs.randint(4)])
v.dump(sys.argv[1]); print('s2 ok', H.max(), 'lamp y', T + 6)
