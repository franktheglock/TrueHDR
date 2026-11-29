"""Raw PQ16 scene dumps -> SDR|HDR1000 wipe composite -> HDR10 HEVC + SDR preview H.264 + keyframes.
usage: compose.py <rawdir> <outdir> [--check]"""
import os, subprocess, sys
from concurrent.futures import ThreadPoolExecutor
from collections import deque
import numpy as np, cv2
from PIL import Image, ImageDraw, ImageFont
import scenes

W, H, FPS = 1920, 1080, scenes.FPS
NF = int(round(scenes.DUR * FPS))
XF = int(.5 * FPS)                                   # cross-dissolve
T_IN0, T_IN1, T_OUT0, T_OUT1 = 1.35, 2.30, 3.30, 4.25  # wipe in, 1.0 s hold, wipe out
PAPER = 203.
f32 = np.float32
TO709 = np.array([[1.6604910, -.5876411, -.0728499], [-.1245505, 1.1328999, -.0083494], [-.0181508, -.1005789, 1.1187297]], f32)
TO2020 = np.array([[.6274039, .3292830, .0433131], [.0690973, .9195404, .0113623], [.0163914, .0880133, .8955953]], f32)
L709, L2020 = np.array([.2126, .7152, .0722], f32), np.array([.2627, .6780, .0593], f32)

def pq_inv(e):
    p = np.power(e, 1 / 78.84375)
    return np.power(np.maximum(p - .8359375, 0) / (18.8515625 - 18.6875 * p), 1 / .1593017578125) * 10000
def pq(n):
    p = np.power(np.clip(n, 0, 10000) / 10000., .1593017578125)
    return np.power((.8359375 + 18.8515625 * p) / (1 + 18.6875 * p), 78.84375)
LUT = pq_inv(np.arange(65536) / 65535.).astype(f32)
# forward PQ via table on a sqrt-spaced axis (fast, < 1e-5 error above 0.001 nit)
QN = 1 << 16
QT = (pq((np.arange(QN + 1) / QN) ** 4 * 1000.) * 65535).astype(f32)
def enc16(n):
    i = np.sqrt(np.sqrt(np.clip(n, 0, 1000) / 1000.)) * QN
    return QT[(i + .5).astype(np.int32)]

def sdr_203(n):
    """TrueHDR's own calibrated SDR path (toneMapRec2020NitsToSdrLinear709), re-hosted at 203 nits in Rec.2020."""
    l = np.maximum((n / f32(PAPER)) @ TO709.T, 0)
    Y = (l @ L709)[..., None]
    m = np.where(Y > .8, .8 + .2 * ((Y - .8) / ((Y - .8) + .2)), Y)
    l = l * (m / np.maximum(Y, 1e-6))
    t = np.clip((Y - 1.2) / 3.3, 0, 1); d = t * t * (3 - 2 * t) * f32(.45)
    l = np.clip(l + (m - l) * np.where(Y > .8, d, 0), 0, 1)
    return (l @ TO2020.T) * f32(PAPER)

def preview709(n):
    """Simulated HDR on an SDR screen: SDR white (203) sits near 77 % signal, 1000 nits reaches 100 %."""
    l = np.maximum(n @ TO709.T, 0); k = 130.
    curve = lambda v: np.minimum(np.where(v > k, k + 184.65 * (1 - np.exp(-(v - k) / 330.)), v) / f32(294.4), 1)
    mx = np.maximum(l.max(-1, keepdims=True), f32(1e-5))
    l = f32(.3) * l * (curve(mx) / mx) + f32(.7) * curve(l)   # mostly per-channel: incandescent orange -> gold, never pink
    l = np.clip(l, 0, 1).astype(f32)
    return np.where(l < .0031308, l * 12.92, 1.055 * np.power(l, f32(1 / 2.4)) - .055)

# ------------------------------------------------------------------ overlays (alpha masks, linear light)
def font(sz, bold=True): return ImageFont.truetype(r'C:\Windows\Fonts\%s' % ('seguisb.ttf' if bold else 'segoeui.ttf'), sz)
def pill(text, sub, right=False):
    S = 2
    f1, f2 = font(34 * S), font(16 * S)
    d = ImageDraw.Draw(Image.new('L', (8, 8)))
    w = int(max(d.textlength(text, f1), d.textlength(sub, f2))) + 44 * S; h = 74 * S
    bg = Image.new('L', (w, h)); fg = Image.new('L', (w, h))
    ImageDraw.Draw(bg).rounded_rectangle((0, 0, w - 1, h - 1), 14 * S, fill=255)
    g = ImageDraw.Draw(fg)
    g.text((w / 2, 27 * S), text, 255, f1, 'mm'); g.text((w / 2, 55 * S), sub, 225, f2, 'mm')
    r = lambda im: np.asarray(im.resize((w // S, h // S), Image.LANCZOS), f32) / 255
    b, t = np.zeros((H, W), f32), np.zeros((H, W), f32)
    x = W - 48 - w // S if right else 48
    b[44:44 + h // S, x:x + w // S] = r(bg); t[44:44 + h // S, x:x + w // S] = r(fg)
    return b * f32(.86), t
B_SDR, B_HDR = pill('SDR', 'Rec.709  203 nits'), pill('HDR1000', 'Rec.2020  1000 nits', True)
def wordmark():
    im = Image.new('L', (W, H)); g = ImageDraw.Draw(im)
    g.text((W / 2, H - 112), 'TrueHDR', 255, font(46), 'mm'); g.text((W / 2, H - 70), 'with SolsticeHDR1000  |  Minecraft 26.3 Fabric', 215, font(21, False), 'mm')
    t = np.asarray(im, f32) / 255
    return np.clip(cv2.GaussianBlur(t, (0, 0), 14) * 1.8, 0, .85), t
WM = wordmark()
ease = lambda u: 4 * u ** 3 if u < .5 else 1 - (-2 * u + 2) ** 3 / 2
ss = lambda a, b, x: (lambda t: t * t * (3 - 2 * t))(min(1, max(0, (x - a) / (b - a))))

def wipe_x(t):
    if t < T_IN0: return 1.03
    if t < T_IN1: return 1.03 + (.5 - 1.03) * ease((t - T_IN0) / (T_IN1 - T_IN0))
    if t < T_OUT0: return .5
    if t < T_OUT1: return .5 + (-.03 - .5) * ease((t - T_OUT0) / (T_OUT1 - T_OUT0))
    return -.03
XS = np.arange(W, dtype=f32) + .5

def blend(n, badge, a, mask, nits=230.):
    b, t = badge
    if a <= 0: return n
    rows = slice(40, 130)
    al = (a * mask)[None, :]
    n[rows] = n[rows] * (1 - (b[rows] * al)[..., None]) + 0
    k = (t[rows] * al)[..., None]
    n[rows] = n[rows] * (1 - k) + f32(nits) * k
    return n

def scene_frame(mm, si, f):
    n = LUT[mm[si][f]]
    t = f / FPS
    x = wipe_x(t) * W
    left = np.clip(x - XS + .5, 0, 1)                # 1 = SDR side, antialiased edge
    c = int(min(W, max(0, np.ceil(x + 1))))
    out = n.copy() if c == 0 else n
    if c > 0:
        s = sdr_203(n[:, :c])
        a = left[:c][None, :, None]
        out = n.copy(); out[:, :c] = s * a + n[:, :c] * (1 - a)
    fa = ss(.35, .9, t)
    out = blend(out, B_SDR, fa, left)
    out = blend(out, B_HDR, 1 - ss(T_OUT1 + .55, T_OUT1 + 1.15, t), 1 - left)
    if -.02 * W < x < 1.02 * W:
        d = np.abs(XS - x)
        core = np.clip(2.0 - d, 0, 1); glow = np.exp(-(d / 9) ** 2) * .16 + np.exp(-(d / 34) ** 2) * .045
        out = out * (1 - core[None, :, None]) + f32(620) * core[None, :, None] + (f32(420) * glow)[None, :, None]
        out = np.minimum(out, 1000)
    return out

ORDER = [s['n'] for s in scenes.SCENES]
TOTAL = len(ORDER) * NF - (len(ORDER) - 1) * XF
def frame(mm, g):
    """global frame -> linear Rec.2020 nits"""
    step = NF - XF
    si = min(g // step, len(ORDER) - 1); f = g - si * step
    n = scene_frame(mm, si, f)
    if f < XF and si > 0:
        a = ss(0, 1, (f + .5) / XF); n = n * f32(a) + scene_frame(mm, si - 1, f + step) * f32(1 - a)
    if si == len(ORDER) - 1:
        t = f / FPS; a = f32(ss(4.6, 5.2, t))
        if a > 0:
            rows = slice(H - 220, H)
            n[rows] = n[rows] * (1 - (WM[0][rows] * a)[..., None]); k = (WM[1][rows] * a)[..., None]
            n[rows] = n[rows] * (1 - k) + f32(203) * k
    n = n * f32(ss(0, .5, g / FPS) * ss(0, .6, (TOTAL - 1 - g) / FPS))
    return n

def work(a):
    mm, g = a
    n = frame(mm, g)
    Y = n @ L2020
    h16 = (enc16(n) + .5).astype(np.uint16)
    p = preview709(n) * 255
    p = (p + f32(.5)).clip(0, 255).astype(np.uint8)
    return g, h16.tobytes(), p, float(n.max()), float(n.max(-1).mean()), float(Y.max()), bool(np.isfinite(n).all())

def main():
    raw, out = sys.argv[1], sys.argv[2]
    os.makedirs(out + '/keyframes', exist_ok=True)
    mm = [np.memmap(f'{raw}/s{n}.raw', np.uint16, 'r', shape=(NF, H, W, 3)) for n in ORDER]
    MD = 'G(13250,34500)B(7500,3000)R(34000,16000)WP(15635,16450)L(10000000,500)'
    c709 = ['-color_primaries', 'bt709', '-color_trc', 'bt709', '-colorspace', 'bt709']
    hdr = subprocess.Popen(['ffmpeg', '-y', '-v', 'error', '-f', 'rawvideo', '-pix_fmt', 'rgb48le', '-s', f'{W}x{H}', '-r', str(FPS), '-i', '-',
        '-vf', 'setparams=colorspace=gbr:color_primaries=bt2020:color_trc=smpte2084:range=pc,zscale=matrix=2020_ncl:primaries=2020:transfer=smpte2084:range=limited:dither=error_diffusion:chromal=topleft,format=yuv420p10le',
        '-c:v', 'libx265', '-preset', 'slow', '-crf', '15', '-profile:v', 'main10', '-tag:v', 'hvc1', '-pix_fmt', 'yuv420p10le', '-color_range', 'tv',
        '-color_primaries', 'bt2020', '-color_trc', 'smpte2084', '-colorspace', 'bt2020nc', '-chroma_sample_location', 'topleft',
        '-x265-params', f'log-level=error:hdr10=1:hdr10-opt=1:repeat-headers=1:aud=1:chromaloc=2:keyint=120:colorprim=bt2020:transfer=smpte2084:colormatrix=bt2020nc:range=limited:master-display={MD}:max-cll=1000,400',
        '-movflags', '+faststart+write_colr', out + '/truehdr_demo_hdr10.mp4'], stdin=subprocess.PIPE)
    sdr = subprocess.Popen(['ffmpeg', '-y', '-v', 'error', '-f', 'rawvideo', '-pix_fmt', 'rgb24', '-s', f'{W}x{H}', '-r', str(FPS), '-i', '-',
        '-vf', 'scale=out_color_matrix=bt709:out_range=tv,format=yuv420p', '-c:v', 'libx264', '-preset', 'slow', '-crf', '19', *c709, '-color_range', 'tv', '-movflags', '+faststart', out + '/truehdr_demo_sdr_preview.mp4'], stdin=subprocess.PIPE)
    step = NF - XF; keys = {}
    for i, s in enumerate(scenes.SCENES):
        slug = s['title'].lower().replace(' ', '_').replace('-', '_')
        for nm, t in (('1_sdr_start', 1.2), ('2_mid_wipe', 2.8), ('3_full_hdr', 5.6)): keys[i * step + int(t * FPS)] = f'{i+1}_{slug}_{nm}.png'
    cll = fall = ymax = 0; ok = True
    with ThreadPoolExecutor(8) as ex:
        q = deque(); g = 0; done = 0
        while done < TOTAL:
            while g < TOTAL and len(q) < 16: q.append(ex.submit(work, (mm, g))); g += 1
            k, h16, p, mx, mean, ym, fin = q.popleft().result()
            hdr.stdin.write(h16); sdr.stdin.write(p.tobytes())
            if k in keys:
                cv2.imwrite(f'{out}/keyframes/{keys[k]}', p[..., ::-1])
            cll, fall, ymax, ok = max(cll, mx), max(fall, mean), max(ymax, ym), ok and fin
            done += 1
            if done % 300 == 0: print(done, TOTAL, flush=True)
    for pr in (hdr, sdr): pr.stdin.close(); pr.wait()
    print(f'frames={TOTAL} dur={TOTAL/FPS:.2f}s measured MaxCLL={cll:.0f} MaxFALL={fall:.0f} Ymax={ymax:.0f} finite={ok} rc={hdr.returncode},{sdr.returncode}')
if __name__ == '__main__': main()
