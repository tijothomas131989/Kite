"""Footage check (D95): compares the device's reading of the development clip with the computer's.

  python3 tools/footage_check.py OUT_DIR
OUT_DIR holds motioncheck.log and gray_050.pgm, gray_300.pgm from tools/footage_check.sh. Fails when
 - a grey frame is not the clip's frame as the computer decodes it (flipped, shifted, swapped
   quarters or wrong frame), judged by correlation with ffmpeg's frame, or
 - the speed per second does not follow the clip (dev-assets/footage/README.md): reversing in
   0:00-0:05, standing 0:06-0:09, forward from 0:11.
Needs ffmpeg and numpy.
"""
import re, subprocess, sys
import numpy as np

CLIP = 'dev-assets/footage/360-quad-19s.mp4'
W, H = 640, 360


def pgm(path):
    b = open(path, 'rb').read()
    m = re.match(rb'P5\s+(\d+)\s+(\d+)\s+255\s', b)
    if not m:
        raise SystemExit(f'{path}: not a grey picture')
    w, h = int(m.group(1)), int(m.group(2))
    return np.frombuffer(b[m.end():m.end() + w * h], np.uint8).reshape(h, w).astype(np.float32)


def ffmpeg_frame(n):
    raw = subprocess.run(['ffmpeg', '-v', 'error', '-i', CLIP, '-vf', f'select=eq(n\\,{n}),scale={W}:{H}:flags=area,format=gray',
                          '-frames:v', '1', '-f', 'rawvideo', '-'], capture_output=True, check=True).stdout
    return np.frombuffer(raw, np.uint8).reshape(H, W).astype(np.float32)


def corr(a, b):
    a = a - a.mean(); b = b - b.mean()
    return float((a * b).sum() / np.sqrt((a * a).sum() * (b * b).sum() + 1e-9))


def main(out):
    bad = []
    for n in (50, 300):
        dev = pgm(f'{out}/gray_{n:03d}.pgm'); ref = ffmpeg_frame(n)
        c = corr(dev, ref)
        alts = {'upside down': corr(dev, ref[::-1]), 'mirrored': corr(dev, ref[:, ::-1]),
                'one frame early': corr(dev, ffmpeg_frame(n - 1)), 'one frame late': corr(dev, ffmpeg_frame(n + 1))}
        print(f'frame {n}: correlation with the clip {c:.3f}; ' + ', '.join(f'{k} {v:.3f}' for k, v in alts.items()))
        print(f'  brightness device {dev.mean():.1f}, computer {ref.mean():.1f}')
        if c < 0.9:
            bad.append(f'frame {n} is not the clip\'s frame (correlation {c:.3f})')
    sec = {int(m.group(1)): float(m.group(2)) for m in re.finditer(r'second (\d+): (-?[\d.]+) km/h', open(f'{out}/motioncheck.log').read())}
    print('speed by second (km/h):', ' '.join(f'{k}:{v:.1f}' for k, v in sorted(sec.items())))
    if not sec:
        bad.append('no speeds in the log')
    else:
        rev = [sec.get(s, 0) for s in range(0, 5)]
        stand = [sec.get(s, 0) for s in range(6, 10)]
        fwd = [sec.get(s, 0) for s in range(12, 19)]
        if np.mean(rev) > -0.5: bad.append(f'0:00-0:05 should be reversing, mean {np.mean(rev):.1f} km/h')
        if max(abs(v) for v in stand) > 1.5: bad.append(f'0:06-0:09 should be standing, up to {max(abs(v) for v in stand):.1f} km/h')
        if np.mean(fwd) < 3: bad.append(f'0:12-0:19 should be forward, mean {np.mean(fwd):.1f} km/h')
    # The world check (D102): the device built splats and the view would have some to draw.
    import os
    wl = open(f'{out}/worldcheck.log').read() if os.path.exists(f'{out}/worldcheck.log') else ''
    for line in wl.splitlines():
        if 'worldcheck' in line or 'world ' in line[:60]: print('  ' + line.split(': ', 1)[-1] if ': ' in line else line)
    if 'World check done' not in wl:
        bad.append('the world check did not finish' + (': ' + re.search(r'World check failed: (.*)', wl).group(1) if 'World check failed' in wl else ''))
    else:
        n = os.path.getsize(f'{out}/splats.bin') // 24 if os.path.exists(f'{out}/splats.bin') else 0
        print(f'splats written by the device: {n}')
        if n < 8000: bad.append(f'the device built only {n} splats')  # 4 views a moment (D105)
        near = [int(m.group(1)) for m in re.finditer(r'(\d+) splats to draw within', wl)]
        if not near or min(near) < 1000: bad.append(f'too few splats to draw near the car: {near}')
    if bad:
        print('FOOTAGE CHECK FAILED:\n  ' + '\n  '.join(bad))
        sys.exit(1)
    print('Footage check passed: the device reads the clip as the computer does.')


if __name__ == '__main__':
    main(sys.argv[1])
