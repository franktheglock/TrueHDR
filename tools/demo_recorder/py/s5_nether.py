"""Scene 5 - Nether bastion bridge over a lava ocean. Lava top y=31, roof y=112."""
import sys
from vox import *

v = Vox(-150, 14, -110, 150, 116, 110)
xx = np.arange(-150, 151)[None, None, :]; yy = np.arange(14, 117)[:, None, None]; zz = np.arange(-110, 111)[None, :, None]
v.mask(yy <= 31, 'lava'); v.mask(yy > 31, AIR); v.mask(yy < 17, 'netherrack')
n1 = fbm(xx / 24., yy / 18., zz / 24., 4, 2); n2 = fbm(xx / 8., yy / 8., zz / 8., 3, 3)
# cavern walls, roof with hanging masses, islands
wallq = np.maximum(np.abs(zz) / 92., np.abs(xx) / 138.) + (n1 - .5) * .75 + (n2 - .5) * .12 + sstep(60, 16, yy) * 0
roof = (yy - 101) / 14. + (fbm(xx / 17., 0 * yy, zz / 17., 4, 7) - .42) * 3.4 + (n2 - .5) * .5
solid = (wallq > .93) | (roof > 0)
isl = 1.25 - np.hypot((xx - 58) / 26., (zz - 52) / 20.) + (n1 - .5) * 1.0 - (yy - 31) / 20.
isl2 = 1.2 - np.hypot((xx + 70) / 24., (zz + 46) / 20.) + (n1 - .5) * 1.0 - (yy - 31) / 24.
solid |= (isl > .55) | (isl2 > .55)
v.mix(solid, [(5, 'netherrack'), (1.6, 'blackstone'), (4, 'netherrack'), (1.3, 'basalt'), (1.2, 'magma_block'), (3, 'netherrack')], 10, 4)
v.mask(v.m_is('magma_block') & (yy > 44), 'netherrack')
from scipy.ndimage import binary_dilation
ex = solid & binary_dilation(v.m_is(AIR), iterations=1)
on = fbm(xx / 5., yy / 5., zz / 5., 3, 33)
v.mask(ex & (on > .68), 'nether_gold_ore'); v.mask(ex & (on < .31), 'nether_quartz_ore')
gl = fbm(xx / 9., 0 * yy, zz / 9., 3, 61)
v.mix(ex & (roof > 0) & (gl > .655) & (np.abs(zz) > 9), [(3, 'glowstone'), (1, 'netherrack'), (.4, 'shroomlight')], 0, 5)
S, F = v.set, v.fill
def bb(x, y, z):
    k = rnd(x, y, z, 5)
    if rnd(x, y, z, 77) < .24: return 'basalt' if k < .5 else 'smooth_basalt' if k < .8 else 'nether_bricks'
    return 'polished_blackstone_bricks' if k < .62 else 'cracked_polished_blackstone_bricks' if k < .78 else 'blackstone' if k < .92 else 'gilded_blackstone' if k < .95 else 'polished_blackstone'

# ---------------------------------------------------------------- great bridge along x
D = 58         # deck level
per, rad, spring = 30, 11.2, 42
for x in range(-142, 143):
    p = (x + per / 2.) % per - per / 2.; ap = abs(p - 0) ; ap = per / 2. - ap    # distance from arch centre (piers at multiples of per)
    for z in range(-6, 7):
        for y in range(18, D + 1):
            if ap < rad and (y < spring or ap * ap + (y - spring) ** 2 * .72 < rad * rad): continue
            if abs(z) == 6 and ap < rad + 1.0 and y < D - 2: continue
            ring = ap < rad + 1.5 and y >= spring - 1 and ap * ap + (y - spring) ** 2 * .72 < (rad + 1.6) ** 2
            S(x, y, z, 'polished_basalt' if ring and abs(z) >= 5 else ('chiseled_polished_blackstone' if ring and ap < .6 else bb(x, y, z)))
        S(x, D, z, 'polished_basalt[axis=x]' if abs(z) <= 1 else ('red_nether_bricks' if (x // 3 + z // 3) % 2 else 'smooth_basalt'))
        if abs(z) == 4: S(x, D, z, 'magma_block' if x % 10 != 5 else 'gilded_blackstone')
        elif abs(z) == 5 or z == 0: S(x, D, z, 'gilded_blackstone' if x % 5 == 0 else 'chiseled_polished_blackstone')
        for y in range(D + 1, D + 12):
            if v.get(x, y, z) and abs(x) < 120: S(x, y, z, AIR)
    if ap < rad and abs(p) > 13.5: pass
    for z in (-7, 7):
        S(x, D, z, 'polished_blackstone_brick_stairs[half=top,facing=%s]' % ('south' if z < 0 else 'north')); S(x, D + 1, z, 'polished_blackstone_bricks' if x % 2 else 'polished_blackstone_brick_wall')
        S(x, D - 4, z, AIR) if False else None
    if x % 10 == 5:
        for z in (-7, 7):
            F(x, D + 1, z, x, D + 3, z, 'polished_blackstone_bricks'); S(x, D + 4, z, 'polished_blackstone_brick_wall'); S(x, D + 5, z, 'soul_lantern' if (x // 10) % 2 == 0 else 'lantern')
# pier buttresses with gold & hanging lanterns under arches
for px in range(-120, 121, 30):
    for z in (-8, 8):
        s_ = 1 if z > 0 else -1
        for k in range(3):
            F(px - 3 + k, 18, z + s_ * 0, px + 3 - k, 40 + k * 6, z + s_ * (2 - k), 'polished_blackstone_bricks')
        F(px, 40, z, px, 54, z, 'polished_basalt'); S(px, 55, z, 'gilded_blackstone'); S(px, 46, z + s_ * 2, 'shroomlight') if False else None
    c = px + 15
    for z in (-3, 3):
        F(c, 48, z, c, 53, z, 'iron_chain'); S(c, 47, z, 'lantern[hanging=true]'); y = 54
        while y < D and v.isair(c, y, z): S(c, y, z, 'iron_chain'); y += 1   # all the way to the arch soffit

# ---------------------------------------------------------------- twin gate towers + great arch at x = 0
def tower(cx, cz, r, y0, y1, crown=True):
    for y in range(y0, y1 + 1):
        rr = r + (.8 if y < y0 + 4 else 0) + (.9 if y > y1 - 3 else 0)
        for x in range(-int(r) - 2, int(r) + 3):
            for z in range(-int(r) - 2, int(r) + 3):
                q = max(abs(x), abs(z), (abs(x) + abs(z)) * .74)
                if rr - 1.6 < q <= rr: S(cx + x, y, cz + z, 'polished_basalt' if max(abs(x), abs(z)) == int(rr) and min(abs(x), abs(z)) == int(rr * .4) else bb(cx + x, y, cz + z))
                elif q <= rr: S(cx + x, y, cz + z, 'blackstone' if y in (y0, y1 - 3) or y < 58 else AIR)
    for i, y in enumerate(range(y0 + 8, y1 - 8, 9)):
        for dx, dz, ax in ((int(r), 0, 'z'), (-int(r), 0, 'z'), (0, int(r), 'x'), (0, -int(r), 'x')):
            for k in range(4):
                S(cx + dx, y + k, cz + dz, 'orange_stained_glass' if k < 3 else 'chiseled_polished_blackstone')
                S(cx + dx - np.sign(dx), y + k, cz + dz - np.sign(dz), 'glowstone' if k < 3 else 'blackstone')
    for x in range(-int(r) - 1, int(r) + 2):
        for z in range(-int(r) - 1, int(r) + 2):
            q = max(abs(x), abs(z), (abs(x) + abs(z)) * .74)
            if r - .3 < q <= r + .9 and (x + z) % 2 == 0: F(cx + x, y1 + 1, cz + z, cx + x, y1 + 2, cz + z, 'polished_blackstone_bricks')
    for x, z in ((int(r), 0), (-int(r), 0), (0, int(r)), (0, -int(r))): F(cx + x, y1 + 1, cz + z, cx + x, y1 + 2, cz + z, 'polished_blackstone_bricks'); S(cx + x, y1 + 3, cz + z, 'soul_lantern')
    F(cx - 1, y1 - 2, cz - 1, cx + 1, y1 - 2, cz + 1, 'gold_block'); F(cx - 1, y1 - 1, cz - 1, cx + 1, y1 + 1, cz + 1, 'glowstone')
for cz in (-15, 15): tower(0, cz, 6.4, 20, 88)
for cz in (-13, 13): tower(-60, cz, 4.6, 20, 76); tower(60, cz, 4.6, 20, 76)
for x in range(-4, 5):                      # great arch between gate towers
    for z in range(-9, 10):
        for y in range(D + 1, 90):
            inside = y < D + 16 and abs(z) < 7.6 or np.hypot(z, (y - (D + 15)) * 1.0) < 7.7
            if not inside and y < 87:
                edge = np.hypot(z, max(0, y - (D + 15))) < 9.0
                S(x, y, z, 'polished_basalt' if abs(x) == 4 and edge else bb(x, y, z))
    for z in range(-9, 10): S(x, 87, z, 'polished_blackstone'); S(x, 88, z, 'polished_blackstone_bricks' if (x + z) % 2 and abs(x) == 4 else AIR)
for z in range(-5, 6):
    for y in range(D + 19, D + 26):
        if np.hypot(z, y - (D + 25.5)) < 0: pass
for x in (-4, 4):                           # gilded rose on both faces
    for z in range(-4, 5):
        for y in range(79, 87):
            q = np.hypot(z, y - 83)
            if q < 2.2: S(x, y, z, 'shroomlight' if q < 1.2 else 'gold_block')
            elif q < 3.2: S(x, y, z, 'gilded_blackstone')
F(0, D + 14, 0, 0, D + 22, 0, 'iron_chain')

def chandelier(cx, cy, cz, r=3, top=None):
    y = cy + 1
    while y < 112 and v.isair(cx, y, cz): S(cx, y, cz, 'iron_chain'); y += 1
    S(cx, cy, cz, 'gold_block')
    for dx, dz in ((1, 0), (-1, 0), (0, 1), (0, -1)):
        for k in range(1, r + 1): S(cx + dx * k, cy, cz + dz * k, 'polished_blackstone_bricks' if k < r else 'gold_block')
        S(cx + dx * r, cy + 1, cz + dz * r, 'lantern'); S(cx + dx * r, cy - 1, cz + dz * r, 'glowstone')
        S(cx + dx * (r - 1), cy - 1, cz + dz * (r - 1), 'iron_chain'); S(cx + dx * (r - 1), cy - 2, cz + dz * (r - 1), 'soul_lantern[hanging=true]')
    F(cx - 1, cy - 2, cz - 1, cx + 1, cy - 1, cz + 1, 'glowstone'); S(cx, cy - 3, cz, 'shroomlight'); S(cx, cy - 4, cz, 'glowstone')
chandelier(0, D + 13, 0, 3)
for x in (-90, -45, -24, 24, 45, 90): chandelier(x, D + 14 + (4 if abs(x) == 45 else 0), 0, 3)
for (x, z) in ((-34, 34), (30, -36), (-14, -42), (82, 30), (-84, 30), (12, 44)): chandelier(x, D + 8, z, 4)

# ---------------------------------------------------------------- lava falls from the roof
for (x, z, hw) in ((-30, -50, 4), (34, 58, 4), (-58, 52, 3), (48, -62, 3), (96, -34, 3), (-104, -20, 3), (4, -70, 2), (-8, 72, 3)):
    for a in range(-hw, hw + 1):
        for b in (0, 1):
            y = 60
            if not v.isair(x + a, y, z + b): continue
            while y < 114 and v.isair(x + a, y, z + b): y += 1
            if rnd(x + a, b, z, 4) < .22 and abs(a) > 0: continue
            for yy_ in range(32, y + (2 if abs(a) < hw else 0)):
                if v.isair(x + a, yy_, z + b) or yy_ >= y: S(x + a, yy_, z + b, 'lava[level=8]')
# basalt columns rising from the sea
rs = np.random.RandomState(3)
for i in range(60):
    x, z = rs.randint(-125, 126), rs.randint(-84, 85)
    if abs(z) < 26: continue
    n = rs.randint(3, 9)
    for k in range(n):
        dx, dz = rs.randint(-4, 5, 2); ht = rs.randint(2, 20) - (abs(dx) + abs(dz))
        F(x + dx, 20, z + dz, x + dx + 1, 31 + max(1, ht), z + dz + 1, 'polished_basalt' if rs.rand() < .4 else 'basalt')
# lava bounce light
for y in (35, 40, 46, 52):
    for z in range(-90, 91, 6):
        for x in range(-132, 133, 6):
            if v.isair(x, y, z): S(x, y, z, 'light[level=%d]' % {35: 14, 40: 12, 46: 11, 52: 9}[y])
for y in (62, 68, 75, 83):
    for x in range(-132, 133, 5):
        for z in (-5, 0, 5):
            if v.isair(x, y, z): S(x, y, z, 'light[level=%d]' % {62: 14, 68: 12, 75: 12, 83: 11}[y])
for y in (64, 74, 84):
    for x in range(-125, 126, 8):
        for z in range(-80, 81, 8):
            if v.isair(x, y, z) and abs(z) > 8: S(x, y, z, 'light[level=10]')
v.dump(sys.argv[1]); print('s5 ok')
