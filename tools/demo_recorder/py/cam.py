"""Camera spline -> per-sub-frame pose list."""
import numpy as np
from scipy.interpolate import CubicSpline

def path(keys, dur, fps=60, K=4, fov=62):
    """keys: [(t 0..1, pos, lookat[, fov])]; 180-degree shutter across K sub-frames."""
    t = np.array([k[0] for k in keys]); P = np.array([k[1] for k in keys], float); L = np.array([k[2] for k in keys], float)
    F = np.array([(k[3] if len(k) > 3 else fov) for k in keys], float)
    sp, sl, sf = [CubicSpline(t, a, bc_type='natural') for a in (P, L, F)]
    n = int(round(dur * fps)); out = []
    for f in range(n):
        for k in range(K):
            u = (f + .5 * k / K) / n
            p, l, fo = sp(u), sl(u), float(sf(u)); d = l - p; d /= np.linalg.norm(d)
            out.append((*p, -np.degrees(np.arctan2(d[0], d[2])), -np.degrees(np.arcsin(d[1])), fo))
    yaw = np.degrees(np.unwrap(np.radians([o[3] for o in out])))
    return [(o[0], o[1], o[2], y, o[4], o[5]) for o, y in zip(out, yaw)]

def write(lines, f):
    with open(f, 'w', newline='\n') as w:
        for l in lines: w.write(' '.join('%.6f' % c for c in l) + '\n')
