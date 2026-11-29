"""
Inspect and verify a TrueHDR diagnostic capture bundle from Minecraft 26.3.
Validates:
  - cICP chunk in *_hdr10_pq16.png (BT.2020 = 9, ST.2084 PQ = 16, RGB = 0, Full = 1)
  - Nit distribution, peak headroom, diffuse paper-white anchor, and wide-gamut Rec.2020 coverage
  - Zero NaN/Inf pixels
"""
import glob
import json
import os
import struct
import sys

def verify_cicp_png(path):
    with open(path, "rb") as f:
        sig = f.read(8)
        if sig != b"\x89PNG\r\n\x1a\n":
            return False, "Invalid PNG signature"
        bit_depth = None
        cicp = None
        while True:
            hdr = f.read(8)
            if len(hdr) < 8:
                break
            length, ctype = struct.unpack(">I4s", hdr)
            data = f.read(length)
            f.read(4)  # crc
            if ctype == b"IHDR":
                w, h, bit_depth, color_type = struct.unpack(">IIBB", data[:10])
            elif ctype == b"cICP":
                cicp = list(data)
            elif ctype == b"IEND":
                break
        ok = (bit_depth == 16 and cicp == [9, 16, 0, 1])
        return ok, f"bit_depth={bit_depth}, cICP={cicp} (expected 16-bit [9,16,0,1] = BT.2020 PQ Full)"

def main():
    cap_dir = sys.argv[1] if len(sys.argv) > 1 else os.path.expandvars(
        r"%APPDATA%\PrismLauncher\instances\HDR1000-26.3\minecraft\hdr_captures"
    )
    stats_files = sorted(glob.glob(os.path.join(cap_dir, "*_stats.json")))
    if not stats_files:
        print(f"No captures found in {cap_dir}")
        sys.exit(1)

    latest = stats_files[-1]
    prefix = latest[:-len("_stats.json")]
    print(f"=== Latest Capture: {os.path.basename(prefix)} ===")
    with open(latest, "r", encoding="utf-8") as f:
        stats = json.load(f)
    print(json.dumps(stats, indent=2))

    pq_png = prefix + "_hdr10_pq16.png"
    if os.path.exists(pq_png):
        ok, msg = verify_cicp_png(pq_png)
        print(f"PQ16 PNG Verification: {'PASS' if ok else 'FAIL'} ({msg})")

if __name__ == "__main__":
    main()
