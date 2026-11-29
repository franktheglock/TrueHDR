"""Scene 1 - sunlit lakeside sanctuary: rotunda island, two-tier aqueduct, cliff waterfall."""
import sys
from vox import *

R = 176
v = Vox(-R, 36, -R, R, 160, R)
X, Y, Z = v.grid()
xx, zz = np.meshgrid(np.arange(-R, R + 1), np.arange(-R, R + 1))
r = np.hypot(xx * .92, zz)
wob = fbm(xx / 34., 0 * xx, zz / 34., 4, 3) - .5
lake = 58 + wob * 34
d = r - lake  # >0 = land
ridge = 1 - np.abs(fbm(xx / 46., 0 * xx, zz / 46., 5, 11) * 2 - 1)
hills = fbm(xx / 26., 0 * xx, zz / 26., 4, 7)
h = np.where(d < 0, 61.5 - np.minimum(7.2, (-d) * .42) + (hills - .5) * 3.2,
             62.4 + np.minimum(d, 24) * .16 + sstep(4, 60, d) * hills * 13)
# mountain amphitheatre, taller to the north
m = sstep(26, 92, d + wob * 22)
north = sstep(30, -120, zz)
h = h + np.where(d > 0, m * (20 + 44 * ridge ** 1.6 * (.55 + .6 * north) + 16 * north), 0)
# waterfall cliff behind the aqueduct (north)
cl = sstep(34, 18, np.abs(xx + 50 + wob * 20)) * sstep(-62, -66, zz + (hills - .5) * 7)
h = np.where(cl > .02, np.maximum(h, 64 + cl * (66 + (hills - .5) * 8)), h)
h = h * (1 - sstep(160, 176, r)) + 45 * sstep(160, 176, r)
# river notch feeding the fall
notch = (np.abs(xx + 50) <= 6) & (zz < -58) & (zz > -98)
H = np.floor(h).astype(int)
H[notch & (H > 124)] = 124
H3 = H[None]

# base materials
v.mask(Y <= H3, 'stone')
v.mask((Y > H3), AIR)
v.mask((Y > H3) & (Y <= 62), 'water')
slope = np.maximum(np.abs(np.gradient(h, axis=0)), np.abs(np.gradient(h, axis=1)))[None]
land = H3 >= 63
soil = land & (slope < 1.25) & (H3 < 124)
v.mask((Y <= H3) & (Y > H3 - 4) & soil, 'dirt')
v.mask((Y == H3) & soil, 'grass_block')
v.mix((Y <= H3) & (Y > H3 - 7) & land & ~soil, [(4, 'stone'), (2, 'andesite'), (1.2, 'cobblestone'), (1, 'tuff'), (2, 'stone')], 7, 21)
v.mix((Y == H3) & land & (slope >= .9) & (slope < 1.35) & (H3 < 120), [(3, 'grass_block'), (2, 'mossy_cobblestone'), (2, 'stone'), (1, 'coarse_dirt')], 5, 5)
v.mask((Y <= H3) & (Y > H3 - 2) & land & (H3 + (hills * 14)[None] > 130), 'snow_block')
bed = H3 < 63
v.mix((Y <= H3) & (Y > H3 - 4) & bed, [(5, 'sand'), (2.4, 'gravel'), (1.5, 'clay'), (3, 'sand')], 9, 31)
shore = land & (H3 <= 63) & (d < 3.2)[None]
v.mix((Y <= H3) & (Y > H3 - 3) & shore, [(4, 'sand'), (2, 'gravel'), (2, 'sand'), (2, 'grass_block')], 8, 33)
# waterfall river + fall sheet
for z in range(-98, -57):
    for x in range(-55, -44):
        if H[z + R, x + R] >= 123:
            v.fill(x, 124, z, x, 125, z, 'water'); v.fill(x, 126, z, x, 138, z, AIR)
lip = {}
for x in range(-55, -44):
    zs = [z for z in range(-75, -40) if H[z + R, x + R] >= 122]
    if not zs: continue
    zf = max(zs) + 1
    for y in range(125, 62, -1):
        if v.isair(x, y, zf): v.set(x, y, zf, 'water[level=8]')
        elif v.get(x, y, zf) not in ('water', 'water[level=8]'):
            zf += 1
            if v.isair(x, y, zf): v.set(x, y, zf, 'water[level=8]')

# ---------------------------------------------------------------- sanctuary island
CX, CZ = 0, 8
G = 64  # plaza level
wall = lambda x, y, z: ['stone_bricks', 'stone_bricks', 'stone_bricks', 'mossy_stone_bricks', 'cracked_stone_bricks', 'andesite'][int(rnd(x, y, z, 4) * 5.99)]
for y in range(48, G):
    disc(v, CX, y, CZ, 16 + (G - y) * .28, lambda x, y, z: ['stone', 'andesite', 'cobblestone', 'mossy_cobblestone'][int(rnd(x, y, z, 5) * 3.99)])
def paving(x, y, z):
    q = ((x - CX) ** 2 + (z - CZ) ** 2) ** .5
    if q > 14.6: return 'polished_andesite'
    if int(q) in (12,): return 'smooth_quartz'
    a = np.arctan2(z - CZ, x - CX)
    return 'calcite' if (int((a + np.pi) / (np.pi / 8)) + int(q / 2)) % 2 else 'polished_diorite'
disc(v, CX, G - 1, CZ, 16, paving)
disc(v, CX, G - 2, CZ, 16.4, 'stone_bricks', 15)
for i, rr in enumerate((11.4, 10.4, 9.4)):
    disc(v, CX, G + i, CZ, rr, 'quartz_bricks' if i % 2 == 0 else 'smooth_quartz')
B = G + 3  # temple floor = B-1 top
disc(v, CX, B - 1, CZ, 9.4, lambda x, y, z: 'gold_block' if abs(np.hypot(x - CX, z - CZ) - 6) < .5 else ('smooth_quartz' if (x + z) % 2 else 'dark_prismarine'))
# columns
for k in range(12):
    a = 2 * np.pi * (k + .5) / 12
    x, z = round(CX + 8.4 * np.cos(a)), round(CZ + 8.4 * np.sin(a))
    v.set(x, B, z, 'chiseled_quartz_block')
    v.fill(x, B + 1, z, x, B + 9, z, 'quartz_pillar')
    v.set(x, B + 10, z, 'gold_block')
# entablature
for y, r1, r0, st in ((B + 11, 9.6, 6.6, 'smooth_quartz'), (B + 12, 10.1, 6.6, 'quartz_bricks'), (B + 13, 10.6, 6.6, 'smooth_quartz')):
    disc(v, CX, y, CZ, r1, st, r0)
for k in range(48):
    a = 2 * np.pi * k / 48
    v.set(CX + 10.1 * np.cos(a), B + 12, CZ + 10.1 * np.sin(a), 'gold_block' if k % 4 == 0 else 'chiseled_quartz_block')
# drum with stained glass
glass = ['yellow_stained_glass', 'orange_stained_glass', 'light_blue_stained_glass', 'cyan_stained_glass', 'red_stained_glass', 'lime_stained_glass']
for y in range(B + 14, B + 19):
    for x in range(-9, 10):
        for z in range(-9, 10):
            q = np.hypot(x, z)
            if 7.0 < q <= 8.0:
                a = (np.arctan2(z, x) + np.pi) / (2 * np.pi) * 24
                pier = int(a) % 4 == 0 or y in (B + 18,)
                v.set(CX + x, y, CZ + z, 'waxed_cut_copper' if pier else glass[(int(a) // 4 * 2 + (y - B)) % 6])
            elif 6.0 < q <= 7.0:
                a = (np.arctan2(z, x) + np.pi) / (2 * np.pi) * 24
                v.set(CX + x, y, CZ + z, ['ochre_froglight', 'shroomlight', 'sea_lantern', 'sea_lantern', 'shroomlight', 'verdant_froglight'][(int(a) // 4 * 2 + (y - B)) % 6])
disc(v, CX, B + 19, CZ, 9, 'waxed_cut_copper', 6.2)
# light core so the stained glass glows
disc(v, CX, B + 13, CZ, 6.6, 'smooth_quartz')
# dome
for y in range(0, 9):
    for x in range(-9, 10):
        for z in range(-9, 10):
            q = (x * x + z * z + (y * 1.0) ** 2) ** .5
            if 7.3 < q <= 8.5:
                a = (np.arctan2(z, x) + np.pi) / (2 * np.pi) * 12
                rib = abs(a - round(a)) < .12 + .02 * y
                v.set(CX + x, B + 20 + y, CZ + z, 'gold_block' if rib else ('oxidized_cut_copper' if rnd(x, y, z, 2) > .25 else 'weathered_cut_copper'))
for y, rr, st in ((B + 28, 2.3, 'gold_block'), (B + 29, 1.4, 'sea_lantern'), (B + 30, 1.4, 'sea_lantern'), (B + 31, 2.3, 'gold_block'), (B + 32, 1.2, 'gold_block')):
    disc(v, CX, y, CZ, rr, st)
v.fill(CX, B + 33, CZ, CX, B + 35, CZ, 'gold_block'); v.set(CX, B + 36, CZ, 'end_rod[facing=up]')
# altar
disc(v, CX, B, CZ, 2.4, 'chiseled_quartz_block'); disc(v, CX, B + 1, CZ, 1.2, 'gold_block')
v.set(CX, B + 2, CZ, 'sea_lantern'); v.set(CX, B + 3, CZ, 'light_blue_stained_glass')
# grand stairs south + causeway west
for i in range(7):
    v.fill(CX - 4, G - 1 - i + 2, CZ + 10 + i, CX + 4, G - 1 - i + 2, CZ + 10 + i, 'quartz_stairs[facing=north]') if i < 3 else None
for i in range(6):
    z = CZ + 16 + i; y = G - 1 - i
    v.fill(CX - 5, 50, z, CX + 5, y - 1, z, 'stone_bricks')
    v.fill(CX - 5, y, z, CX + 5, y, z, 'stone_brick_stairs[facing=north' + (',waterlogged=true' if y <= 62 else '') + ']')
    for sx in (-6, 6): v.fill(CX + sx, 50, z, CX + sx, G, z, wall)
for sx in (-6, 6):
    for z in (CZ + 15, CZ + 21):
        v.fill(CX + sx, G, z, CX + sx, G + 3, z, 'quartz_pillar'); v.set(CX + sx, G + 4, z, 'gold_block')
# cypress-like planters around plaza
for k in range(8):
    a = 2 * np.pi * (k + .5) / 8
    x, z = round(CX + 13.4 * np.cos(a)), round(CZ + 13.4 * np.sin(a))
    if abs(x - CX) < 6 and z > CZ: continue
    v.fill(x - 1, G, z - 1, x + 1, G, z + 1, 'quartz_bricks'); v.set(x, G, z, 'grass_block')
    for yy in range(1, 8):
        rr = [0, 1.2, 1.5, 1.5, 1.2, 1.0, .7, .3][yy]
        disc(v, x, G + yy, z, rr, 'azalea_leaves[persistent=true]' if yy % 3 else 'flowering_azalea_leaves[persistent=true]')
# low arched causeway to the east shore
for x in range(CX + 16, CX + 66):
    t = (x - (CX + 16)) / 50.
    y = G - 1 + int(round(3 * np.sin(np.pi * t)))
    if v.get(x, y, CZ) not in (None, AIR, 'water') and x > CX + 45: break
    for z in range(CZ - 3, CZ + 4):
        v.set(x, y, z, 'polished_andesite' if abs(z - CZ) < 2 else wall(x, y, z))
        arch = ((x - CX - 16) % 10) - 5
        under = y - 1 - int(np.sqrt(max(0, 22 - arch * arch)) * .9) if abs(arch) < 4.7 else 48
        for yy in range(48, y):
            if abs(arch) >= 4 or yy >= y - 1 - max(0, 5 - int(np.sqrt(max(0, 25 - arch * arch)))):
                v.set(x, yy, z, wall(x, yy, z))
        if abs(z - CZ) == 3: v.set(x, y + 1, z, 'stone_brick_wall')
    if (x - CX - 16) % 10 == 5:
        for z in (CZ - 3, CZ + 3): v.fill(x, y + 1, z, x, y + 3, z, 'stone_brick_wall'); v.set(x, y + 4, z, 'gold_block')

# ---------------------------------------------------------------- aqueduct (east-west) at z=-24
AZ = -24
def aq(x, y, z):
    q = rnd(x, y, z, 8)
    return 'stone_bricks' if q < .62 else 'mossy_stone_bricks' if q < .74 else 'cracked_stone_bricks' if q < .84 else 'andesite' if q < .94 else 'polished_andesite'
L0, L1 = -100, 100
per, t1, t2 = 18, 84, 98   # lower arch period, tier tops
for x in range(L0, L1 + 1):
    p = (x - 9) % per - per / 2 + .0        # distance from arch centre
    ap = abs(p)
    for z in range(AZ - 3, AZ + 4):
        depth = abs(z - AZ)
        for y in range(44, t1 + 1):
            rad = 6.5
            spring = 74
            openl = ap < rad and (y < spring or (ap * ap + (y - spring) ** 2) < rad * rad)
            if openl: continue
            ring = ap < rad + 1.2 and y >= spring and (ap * ap + (y - spring) ** 2) < (rad + 1.25) ** 2
            st = 'polished_deepslate' if ring else aq(x, y, z)
            if ring and ap < .8: st = 'gold_block' if depth == 3 else 'chiseled_stone_bricks'
            if y in (spring - 1,) and ap >= rad: st = 'polished_andesite'
            v.set(x, y, z, st)
        v.set(x, t1, z, 'polished_andesite')
    for z in (AZ - 4, AZ + 4):
        v.set(x, t1, z, 'stone_brick_stairs[facing=%s,half=top]' % ('south' if z < AZ else 'north'))
        if ap >= 7.0: v.fill(x, 44, z, x, 73, z, aq)
    # upper tier
    p2 = (x - 4.5) % 9 - 4.5; ap2 = abs(p2)
    for z in range(AZ - 2, AZ + 3):
        for y in range(t1 + 1, t2 + 1):
            rad = 3.6; spring = t1 + 7
            if ap2 < rad and (y < spring or ap2 ** 2 + (y - spring) ** 2 < rad * rad): continue
            ring = ap2 < rad + 1 and y >= spring and ap2 ** 2 + (y - spring) ** 2 < (rad + 1.2) ** 2
            v.set(x, y, z, 'polished_deepslate' if ring else aq(x, y, z))
        v.set(x, t2, z, 'polished_andesite')
    for z in (AZ - 3, AZ + 3):
        v.set(x, t2, z, 'stone_brick_stairs[facing=%s,half=top]' % ('south' if z < AZ else 'north'))
    v.fill(x, t2 + 1, AZ - 2, x, t2 + 2, AZ - 2, aq); v.fill(x, t2 + 1, AZ + 2, x, t2 + 2, AZ + 2, aq)
    v.fill(x, t2 + 1, AZ - 1, x, t2 + 1, AZ + 1, 'water')
    if x % 9 == 4: v.set(x, t2 + 3, AZ - 2, 'lantern'); v.set(x, t2 + 3, AZ + 2, 'lantern')
# spouts spilling off the aqueduct
for x in (-36, 36):
    v.fill(x - 1, t2 + 1, AZ + 2, x + 1, t2 + 1, AZ + 2, 'water')
    v.fill(x - 1, t2 + 2, AZ + 2, x + 1, t2 + 2, AZ + 2, 'chiseled_stone_bricks')
    v.fill(x - 1, t2 + 1, AZ + 3, x + 1, t2 + 1, AZ + 3, 'water[level=1]')
    v.fill(x - 1, 63, AZ + 5, x + 1, t2 + 1, AZ + 5, 'water[level=8]')
    v.fill(x - 1, t2 + 1, AZ + 4, x + 1, t2 + 1, AZ + 4, 'water[level=2]')
    v.fill(x - 1, t2, AZ + 4, x + 1, t2, AZ + 4, 'chiseled_stone_bricks')
# clear terrain poking above the aqueduct deck near its line
for x in range(L0, L1 + 1):
    for z in range(AZ - 1, AZ + 2):
        for y in range(t2 + 2, t2 + 6):
            if v.get(x, y, z) in ('stone', 'dirt', 'grass_block'): v.set(x, y, z, AIR)

# ---------------------------------------------------------------- vegetation
rs = np.random.RandomState(5)
def top(x, z):
    return H[z + R, x + R]
def free(x, z, rad):
    if abs(z - AZ) < 7 + rad and abs(x) < 105: return False
    if np.hypot(x - CX, z - CZ) < 24 + rad: return False
    if any((x - a) ** 2 + (z - b) ** 2 < (rad + 8) ** 2 for a, b in CAMP): return False
    return True
used = []
import cam, scenes
CAMP = [(p[0], p[2]) for p in cam.path(scenes.SCENES[0]['keys'], 7, 6, 1)]
def spot(x, z, rad):
    if not free(x, z, rad): return False
    y = top(x, z)
    if v.get(x, y, z) != 'grass_block': return False
    if any((x - a) ** 2 + (z - b) ** 2 < (rad + c) ** 2 for a, b, c in used): return False
    used.append((x, z, rad)); return True
# hero trees near the shore first
for i in range(3000):
    a = rs.uniform(0, 2 * np.pi); q = rs.uniform(48, 92)
    x, z = int(np.cos(a) * q), int(np.sin(a) * q)
    if len(used) > 60 or not spot(x, z, 5.5): continue
    y = top(x, z) + 1; k = rs.rand()
    if k < .16: tree(v, x, y, z, rs.randint(6, 8), 'cherry_log', 'cherry_leaves', i, 5.0, 6)
    elif k < .45: tree(v, x, y, z, rs.randint(8, 12), 'birch_log', 'birch_leaves', i, 3.4, 4)
    else: tree(v, x, y, z, rs.randint(8, 12), 'oak_log', 'oak_leaves', i, 5.2, 6, 1)
for i in range(9000):
    x, z = rs.randint(-165, 166, 2)
    if len(used) > 560 or not spot(x, z, 3): continue
    y = top(x, z) + 1
    if y > 84 or rs.rand() < .5: conifer(v, x, y, z, rs.randint(10, 20), i)
    else: tree(v, x, y, z, rs.randint(6, 10), 'oak_log', 'oak_leaves', i, 4, 5)
flowers = ['poppy', 'dandelion', 'oxeye_daisy', 'cornflower', 'orange_tulip', 'azure_bluet', 'red_tulip', 'white_tulip']
fn = fbm(xx / 12., 0 * xx, zz / 12., 3, 77)
for z in range(-110, 111):
    for x in range(-110, 111):
        y = top(x, z)
        if v.get(x, y, z) == 'grass_block' and v.isair(x, y + 1, z):
            k = rs.rand()
            if fn[z + R, x + R] > .56 and k < .32: v.set(x, y + 1, z, flowers[int(fn[z + R, x + R] * 60) % 8])
            elif k < .42: v.set(x, y + 1, z, 'short_grass')
            elif k < .46: v.set(x, y + 1, z, 'fern')
        elif y < 60 and v.get(x, y + 1, z) == 'water' and rs.rand() < .10 and np.hypot(x - CX, z - CZ) > 24:
            v.set(x, y + 1, z, 'seagrass')
# lily pads + reeds along the shore
for z in range(-90, 91):
    for x in range(-90, 91):
        dd = d[z + R, x + R]
        if -7 < dd < -1 and v.get(x, 62, z) == 'water' and v.isair(x, 63, z) and rs.rand() < .05: v.set(x, 63, z, 'lily_pad')
v.dump(sys.argv[1])
print('s1 ok', H.max())
