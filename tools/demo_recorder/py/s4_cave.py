"""Scene 4 - sealed deepslate cavern: lava cascade, dark pool, rock bridge + lone torch, ruby ore & crystal grotto. Origin x=6000."""
import sys
from vox import *

OX, W = 6000, -32      # W = topmost water block of the pool
v = Vox(OX - 84, -60, -58, OX + 84, 24, 58)
xx = np.arange(-84, 85)[None, None, :]; yy = np.arange(-60, 25)[:, None, None]; zz = np.arange(-58, 59)[None, :, None]
n1 = fbm(xx / 19., yy / 15., zz / 19., 4, 5); n2 = fbm(xx / 8., yy / 8., zz / 8., 3, 8)
q = (xx / 64.) ** 2 + ((yy + 20) / np.where(yy > -20, 29., 24.)) ** 2 + (zz / 40.) ** 2
rock_col = fbm(xx / 11., 0 * yy, zz / 11., 3, 21)     # ribs on the walls
f = q + (n1 - .5) * 1.0 + (n2 - .5) * .28 + (rock_col - .5) * .35 * sstep(.35, .9, q)
open_ = f < .86
# side alcove (crystal grotto) on -z side
q2 = ((xx + 10) / 18.) ** 2 + ((yy + 24) / 12.) ** 2 + ((zz + 42) / 14.) ** 2
open_ |= (q2 + (n2 - .5) * .5) < .8
edge = (np.abs(xx) > 80) | (np.abs(zz) > 54) | (yy < -57) | (yy > 20)
open_ &= ~edge
solid = ~open_
v.mask(solid, 'deepslate')
v.mix(solid, [(5, 'deepslate'), (2.2, 'cobbled_deepslate'), (1.3, 'tuff'), (2.5, 'deepslate'), (.9, 'stone'), (.7, 'andesite'), (.8, 'smooth_basalt')], 9, 4)
v.mask(open_ & (yy > W), AIR); v.mask(open_ & (yy <= W), 'water')
v.mask(open_ & (yy <= W - 7), 'deepslate')
v.mix(solid & (yy < W - 4), [(3, 'cobbled_deepslate'), (2, 'gravel'), (2, 'tuff'), (2, 'deepslate')], 6, 14)
A = v.a
def isopen(x, y, z): g = v.get(OX + x, y, z); return g in (AIR, 'water')
def air(x, y, z): return v.get(OX + x, y, z) == AIR
S = lambda x, y, z, st: v.set(OX + x, y, z, st)

# ------------------------------------------------ stalactites / stalagmites / columns
rs = np.random.RandomState(4)
for i in range(130):
    x, z = rs.randint(-62, 63), rs.randint(-38, 39)
    y = -20
    if not air(x, y, z) or (abs(z) < 8 and abs(x) < 44): continue
    while y < 22 and air(x, y, z): y += 1
    L = rs.randint(4, 17); R = rs.uniform(1.2, 2.9)
    for k in range(-2, L):
        rr = R * (1 - max(k, 0) / L) ** .8
        disc(v, OX + x, y - k, z, rr, lambda a, b, c: 'deepslate' if rnd(a, b, c, 1) < .6 else ('tuff' if rnd(a, b, c, 2) < .5 else 'dripstone_block'))
    for k in range(2):
        if air(x, y - L - k + 0, z): S(x, y - L - k, z, 'pointed_dripstone[vertical_direction=down,thickness=%s]' % ('frustum' if k == 0 else 'tip'))
for (x, z, R) in ((-38, -24, 4.2), (-46, 20, 5), (22, 27, 4.6), (34, -27, 5), (-14, 31, 3.6)):   # great columns
    for y in range(-56, 20):
        rr = R * (1 + .5 * ((y + 18) / 26.) ** 2) + (float(fbm(x / 3., y / 4., z / 3., 2, 3)) - .5) * 2
        disc(v, OX + x, y, z, rr, lambda a, b, c: 'deepslate' if rnd(a, b // 2, c, 1) < .55 else ('cobbled_deepslate' if rnd(a, b, c, 2) < .5 else 'tuff'))

# ------------------------------------------------ lava cascade on the +x wall with terraces, lava basin at pool edge
def gap(x, z, k):   # coherent gaps split the curtain into streams
    return float(noise3(z / 2.3, x * .37, k * 1.7, 41)) > .60
def curtain(xb, z0, w, ytop, ybot, k):
    for z in range(z0 - w, z0 + w + 1):
        e = abs(z - z0) / (w + .01); back = int(round(2.4 * e * e + (float(noise3(z / 2., k, 0, 5)) - .5) * 1.6))
        for y in range(ybot, ytop + 4):
            for b in (1, 2, 3): S(xb + back + b, y, z, 'deepslate' if rnd(b, y // 2, z, 6) < .55 else 'smooth_basalt' if rnd(b, y, z, 7) < .5 else 'blackstone')
        if gap(xb, z, k) and w > 1:
            S(xb + back, ybot, z, 'blackstone'); continue
        tp = ytop - int(rnd(xb, k, z, 9) * 4 * (e > .45))
        for y in range(ybot, tp + 1): S(xb + back, y, z, 'lava[level=8]')
def shelf(xb, z0, dx, ly, w):
    for x in range(xb - dx - 3, xb + 4):
        for z in range(z0 - w - 3, z0 + w + 4):
            d = np.hypot((x - xb - 1) / (dx + 1.8), (z - z0) / (w + 1.4)) + (float(noise3(x / 2.2, ly, z / 2.2, 4)) - .5) * .45
            if d < 1.1:
                th = int(2 + 5 * (1 - d / 1.1) + rnd(x, 1, z, 2) * 3)
                for k in range(1, th + 1): S(x, ly - k, z, 'magma_block' if k == 1 and rnd(x, 2, z, 3) < .35 else ('deepslate' if rnd(x, k, z, 8) < .5 else 'blackstone'))
                if d < .84: S(x, ly, z, 'lava')
                else: S(x, ly, z, 'blackstone' if rnd(x, 7, z, 2) < .62 else 'magma_block')
                if d >= .9 and rnd(x, 8, z, 2) < .16 and x < xb:
                    S(x, ly, z, 'lava')
                    for k in range(0, int(3 + rnd(x, 9, z, 2) * 9)):
                        if v.get(OX + x - 1, ly - k, z) == AIR: S(x - 1, ly - k, z, 'lava[level=8]')
                        else: break
def cascade(x0, z0, hw, ytop, terraces):
    xb, yb, wb, zb = x0, ytop, hw, z0
    for k, (dx, ly, nw, zc) in enumerate(terraces):
        curtain(xb, zb, wb, yb, ly, k); shelf(xb, zc, dx, ly, nw)
        xb, yb, wb, zb = xb - dx, ly, nw, zc
    curtain(xb, zb, wb, yb, W + 1, 9)
# viewing volume in front of the fall
for y in range(W + 1, 13):
    for z in range(-12, 17):
        for x in range(14, 47):
            if np.hypot((z - 2) / 11., (y + 12) / 24.) < 1 and v.get(OX + x, y, z) != 'water': S(x, y, z, AIR)
for y in range(W + 1, 14):
    for z in range(-13, 18):
        for x in range(46, 56): S(x, y, z, ['deepslate', 'cobbled_deepslate', 'tuff', 'smooth_basalt'][int(rnd(x, y, z, 3) * 3.99)])
for x in range(16, 46):          # basin at the pool edge
    for z in range(-18, 23):
        d = np.hypot((x - 34) / 12., (z - 2) / 15.) + (float(noise3(x / 4., 0, z / 4., 3)) - .5) * .4
        if d < 1.18:
            for y in range(W - 8, W + 1): S(x, y, z, 'deepslate' if rnd(x, y, z, 2) < .6 else 'blackstone')
            if d < .84: S(x, W, z, 'lava'); S(x, W - 1, z, 'magma_block')
            elif d < .98: S(x, W, z, 'magma_block' if rnd(x, 0, z, 4) < .4 else 'blackstone'); S(x, W + 1, z, 'blackstone' if rnd(x, 1, z, 4) < .3 else AIR)
cascade(47, 7, 3, 17, [(3, 4, 4, 5), (4, -6, 6, 0), (4, -17, 7, 4)])
curtain(46, -8, 1, 10, -14, 21); shelf(45, -9, 3, -15, 2); curtain(42, -10, 1, -15, W + 1, 22)
curtain(45, 14, 1, 0, W + 1, 23)

# secondary thin falls
for (x, z) in ((6, -35), (8, 36), (-34, 33)):
    y = -16
    while y < 20 and v.get(OX + x, y, z) in (AIR, 'water'): y += 1
    for yy_ in range(W + 1, y + 1):
        for dz in (0, 1):
            if v.get(OX + x, yy_, z + dz) in (AIR,): S(x, yy_, z + dz, 'lava[level=8]')
    for dx in range(-3, 4):
        for dz in range(-3, 5):
            if np.hypot(dx, dz - .5) < 3.4:
                for yy_ in range(W - 8, W + 1): S(x + dx, yy_, z + dz, 'blackstone' if yy_ < W or np.hypot(dx, dz - .5) > 2.1 else 'lava')

# ------------------------------------------------ natural rock bridge along z across the mid pool, with the lone torch
for z in range(-44, 45):
    t = z / 44.
    yc = -22 - 5.0 * abs(t) ** 1.2 + (float(noise3(z / 7., 1, 0, 6)) - .5) * 1.6 + 2
    cx = -6 + 5 * np.sin(z / 15.) ; wd = 2.1 + 2.6 * abs(t) ** 1.5 + float(noise3(z / 5., 4, 0, 2))
    th = 2.2 + 11 * abs(t) ** 2.4
    for x in range(-12, 13):
        d = abs(x) / wd
        if d < 1:
            for y in range(int(yc - th * (1 - d * d)) , int(yc) + 1): S(round(cx + x), y, z, ['deepslate', 'cobbled_deepslate', 'tuff', 'deepslate'][int(rnd(x, y, z, 3) * 3.99)])
            for y in range(int(yc) + 1, int(yc) + 7): S(round(cx + x), y, z, AIR) if abs(z) < 38 else None
bx, bz = -6, 1
y = -10
while air(bx, y, bz): y -= 1
for dx, dz, hh in ((0, 0, 2), (1, 0, 1), (0, 1, 1), (-1, 0, 1), (0, -1, 1)):
    for k in range(hh): S(bx + dx, y + 1 + k, bz + dz, 'cobbled_deepslate')
S(bx, y + 3, bz, 'torch'); TORCH = (bx, y + 3, bz)

# ------------------------------------------------ crystals + ores on exposed surfaces
from scipy.ndimage import binary_dilation
op = v.m_is(AIR); wat = v.m_is('water')
rock = v.m_is('deepslate', 'cobbled_deepslate', 'tuff', 'stone', 'andesite', 'smooth_basalt')
exposed = rock & binary_dilation(op | wat, iterations=1)
Xg, Yg, Zg = [np.broadcast_to(a, v.a.shape) for a in (xx, yy, zz)]
on = fbm(xx / 6.5, yy / 5., zz / 6.5, 3, 33)
red = exposed & (on > .70) & (Xg < 30) & (Yg > W - 3)
v.mix(red, [(3, 'deepslate_redstone_ore[lit=true]'), (1.2, 'deepslate'), (.5, 'redstone_ore[lit=true]')], 0, 3)
on2 = fbm(xx / 5., yy / 5., zz / 5., 3, 55)
v.mask(exposed & (on2 > .715) & (Xg > -50), 'deepslate_gold_ore'); v.mask(exposed & (on2 < .275), 'deepslate_diamond_ore')
g_ = exposed & (q2 + (n2 - .5) * .4 < 1.25)
v.mix(g_, [(2.2, 'calcite'), (2, 'smooth_basalt'), (.6, 'amethyst_block'), (2, 'calcite'), (1, 'deepslate_diamond_ore'), (2, 'tuff')], 4, 7)
for yi, zi, xi in zip(*np.nonzero(g_)):
    x, y, z = xi - 84, yi - 60, zi - 58
    if rs.rand() > .05: continue
    for dx, dy, dz, f_ in ((0, 1, 0, 'up'), (0, -1, 0, 'down'), (1, 0, 0, 'east'), (-1, 0, 0, 'west'), (0, 0, 1, 'south'), (0, 0, -1, 'north')):
        if air(x + dx, y + dy, z + dz):
            S(x + dx, y + dy, z + dz, ('amethyst_cluster' if rs.rand() < .7 else 'large_amethyst_bud') + f'[facing={f_}]'); break
# bounce light (invisible light blocks): strong around the lava, faint elsewhere so shape reads but stays dark
for y in range(W + 3, 18, 5):
    for z in range(-52, 53, 5):
        for x in range(-74, 60, 5):
            if not air(x, y, z): continue
            d = min(np.hypot(np.hypot(x - 40, (z - 2)), (y + 14) * .6), 14 + np.hypot(x - 6, z + 35), 14 + np.hypot(x - 8, z - 36), 16 + np.hypot(x + 34, z - 33))
            if d < 13: lv = 14
            elif d < 24: lv = 12
            elif d < 38: lv = 10
            else: lv = 8 if rnd(x, y, z, 5) < .6 else 0
            if lv: S(x, y, z, f'light[level={lv}]')
v.dump(sys.argv[1]); print('s4 ok torch', TORCH)
