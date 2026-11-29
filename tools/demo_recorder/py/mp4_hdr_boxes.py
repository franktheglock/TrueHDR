"""Insert container-level mdcv + clli boxes into the hvc1 sample entry of a faststart MP4 (in place)."""
import struct, sys
CONT = [b'moov', b'trak', b'mdia', b'minf', b'stbl', b'stsd']
f = sys.argv[1]; d = bytearray(open(f, 'rb').read())

def boxes(a, b):
    while a + 8 <= b:
        n, t = struct.unpack('>I4s', d[a:a + 8]); h = 8
        if n == 1: n = struct.unpack('>Q', d[a + 8:a + 16])[0]; h = 16
        if n == 0: n = b - a
        yield a, n, t, h; a += n

mdcv = struct.pack('>I4s6H2H2I', 32, b'mdcv', 13250, 34500, 7500, 3000, 34000, 16000, 15635, 16450, 10000000, 500)
clli = struct.pack('>I4s2H', 12, b'clli', 1000, 400)
top = list(boxes(0, len(d))); pos = {t: a for a, n, t, h in top}
a, b, chain = 0, len(d), []
for c in CONT:
    for p, n, t, h in boxes(a, b):
        if t == c:
            if c == b'trak' and b'hvc1' not in d[p:p + n]: continue
            chain.append(p); a, b = p + h + (8 if c == b'stsd' else 0), p + n; break
p, n, t, h = next(boxes(a, b)); assert t == b'hvc1', t
kids = [x[2] for x in boxes(p + 86, p + n)]; print('before', kids)
if b'mdcv' in kids: sys.exit('already present')
ins = mdcv + clli; at = p + n
if pos[b'moov'] < pos[b'mdat']:                      # chunk offsets move with the insertion
    i = pos[b'moov']; end = i + struct.unpack('>I', d[i:i + 4])[0]
    for tag, fmt, w in ((b'stco', '>I', 4), (b'co64', '>Q', 8)):
        k = d.find(tag, i, end)
        while k >= 0:
            cnt = struct.unpack('>I', d[k + 8:k + 12])[0]
            for j in range(cnt):
                o = k + 12 + j * w; d[o:o + w] = struct.pack(fmt, struct.unpack(fmt, d[o:o + w])[0] + len(ins))
            k = d.find(tag, k + 4, end)
for q in chain + [p]: d[q:q + 4] = struct.pack('>I', struct.unpack('>I', d[q:q + 4])[0] + len(ins))
d[at:at] = ins
open(f, 'wb').write(d); print('inserted', len(ins), 'bytes')
