"""Soft layers for the Orrery voyage's depth: a sky that repeats from top to bottom and cloud sprites lit from the
upper left, which the game stands at different distances. Writes voyage_deep, voyage_puff_* and voyage_pillars
.webp in the current folder. Needs voyage_nebula.webp (from voyage.py), there or named as the argument."""
import numpy as np
from PIL import Image

import sys
NEBULA = sys.argv[1] if len(sys.argv) > 1 else 'voyage_nebula.webp'
rng = np.random.default_rng(23)
_L = rng.random((64, 64, 64)).astype(np.float32)

def noise(p):
    i = np.floor(p).astype(np.int64); f = (p - i).astype(np.float32); f = f * f * (3 - 2 * f)
    x, y, z = i[..., 0] & 63, i[..., 1] & 63, i[..., 2] & 63
    X, Y, Z = (x + 1) & 63, (y + 1) & 63, (z + 1) & 63
    fx, fy, fz = f[..., 0], f[..., 1], f[..., 2]
    a = _L[x, y, z] * (1 - fx) + _L[X, y, z] * fx; b = _L[x, Y, z] * (1 - fx) + _L[X, Y, z] * fx
    c = _L[x, y, Z] * (1 - fx) + _L[X, y, Z] * fx; d = _L[x, Y, Z] * (1 - fx) + _L[X, Y, Z] * fx
    return (a * (1 - fy) + b * fy) * (1 - fz) + (c * (1 - fy) + d * fy) * fz

def fbm(p, octaves=6, gain=0.56):
    s, a, t = 0, 1.0, 0
    for o in range(octaves):
        s = s + a * noise(p * 2.03 ** o + o * 11.7); t += a; a *= gain
    return s / t

def smooth(a, b, x):
    t = np.clip((x - a) / (b - a), 0, 1); return t * t * (3 - 2 * t)

def save(rgb, alpha, name, q=84):
    a = (np.clip(np.dstack([rgb, alpha]) if alpha is not None else rgb, 0, 1) * 255 + 0.5).astype(np.uint8)
    Image.fromarray(a).save('voyage_' + name + '.webp', quality=q, method=6)

def col(v): return np.array([(v >> 16) & 255, (v >> 8) & 255, v & 255], np.float32) / 255

def mix(a, b, t): return a * (1 - t[..., None]) + b * t[..., None]

def deep():
    W, H = 540, 1170
    y, x = np.mgrid[0:H, 0:W].astype(np.float32)
    turn = y / H * 2 * np.pi
    p = np.stack([x / 190, np.cos(turn) * 2.0, np.sin(turn) * 2.0], -1)
    warp = np.stack([fbm(p + 3.1), fbm(p + 8.4), fbm(p + 1.7)], -1) - 0.5
    q = p + warp * 2.2
    a = fbm(q); b = fbm(q * 0.8 + 17); c = fbm(q * 1.6 + 5)
    rgb = np.zeros((H, W, 3), np.float32) + col(0x070A22)
    rgb = mix(rgb, col(0x2A1C6E), smooth(0.38, 0.68, a))
    rgb = mix(rgb, col(0x0E6E86), smooth(0.50, 0.74, b) * 0.8)
    rgb = mix(rgb, col(0x8E2C7C), smooth(0.56, 0.78, c) * 0.65)
    rgb *= (0.72 + 0.55 * fbm(q * 3.0 + 2))[..., None]
    rgb = mix(rgb, col(0x03040C), smooth(0.52, 0.68, fbm(q * 2.2 + 29)) * 0.75)
    for n, bright in ((2600, 0.55), (240, 0.95)):
        sx = rng.integers(1, W - 1, n); sy = rng.integers(1, H - 1, n)
        v = rng.random(n) ** 3 * bright + 0.12
        for i in range(n):
            tint = col([0xFFFFFF, 0xBFD8FF, 0xFFE2BC][i % 3])
            rgb[sy[i], sx[i]] += tint * v[i]
            if bright > 0.9:
                for dx, dy in ((1, 0), (-1, 0), (0, 1), (0, -1)): rgb[sy[i] + dy, sx[i] + dx] += tint * v[i] * 0.4
    save(rgb, None, 'deep', 80)

def puff(name, dark, mid, light, seed, holes=0.5, size=384):
    y, x = np.mgrid[0:size, 0:size].astype(np.float32)
    u = (x / size - 0.5) * 2; v = (y / size - 0.5) * 2
    p = np.stack([u * 2.1 + seed * 7.3, v * 2.1 + seed * 3.1, np.full_like(u, seed * 1.9)], -1)
    warp = np.stack([fbm(p + 3.1), fbm(p + 8.4), fbm(p + 1.7)], -1) - 0.5
    q = p + warp * 1.8
    n = fbm(q * 1.2)
    edge = np.sqrt(u * u + v * v * 1.15) + (fbm(q * 1.5 + 4) - 0.5) * 1.1
    den = smooth(1.0, 0.25, edge) * smooth(holes - 0.2, holes + 0.22, n)
    den *= smooth(1.0, 0.8, np.maximum(np.abs(u), np.abs(v)))
    # Light from the upper left: brighter where the cloud thins towards it.
    towards = fbm((q + np.array([-0.16, -0.2, 0.0])) * 1.2)
    lit = np.clip((n - towards) * 6 + 0.45, 0, 1)
    rgb = mix(np.zeros((size, size, 3), np.float32) + col(dark), col(mid), smooth(0.1, 0.6, lit))
    rgb = mix(rgb, col(light), smooth(0.62, 1.0, lit))
    rgb *= (0.8 + 0.45 * fbm(q * 4.0))[..., None]
    save(rgb, np.clip(den * 1.25, 0, 1), name)

deep()
puff('puff_teal', 0x07384F, 0x17A7A8, 0xC8FFF0, 1)
puff('puff_rose', 0x3B0D4A, 0xC0388A, 0xFFD0E4, 2)
puff('puff_gold', 0x4A1A10, 0xE0803A, 0xFFF0B8, 3)
puff('puff_dust', 0x0C0608, 0x3A1C18, 0xE08A4A, 4, 0.47)
puff('puff_white', 0xB4B4CA, 0xE4E0EA, 0xFFFFFF, 5, 0.24)
puff('puff_fire', 0x6A1004, 0xFF6A14, 0xFFF2B0, 6, 0.52)
puff('puff_ice', 0x0A2C74, 0x2E9CFF, 0xE0FCFF, 7, 0.52)

def pillars():
    """The pillars with the sky's square edge taken off, so they can stand among the clouds."""
    im = np.asarray(Image.open(NEBULA).convert('RGB'), np.float32) / 255
    H, W = im.shape[:2]
    y, x = np.mgrid[0:H, 0:W].astype(np.float32)
    u = (x / W - 0.5) * 2; v = (y / H - 0.5) * 2
    p = np.stack([u * 2.4, v * 3.6, np.full_like(u, 3.3)], -1)
    edge = np.sqrt(u * u + v * v) + (fbm(p) - 0.5) * 0.9
    # The dark columns stand out; the bright gas behind them mostly thins away.
    dark = smooth(0.55, 0.22, im.mean(-1))
    alpha = smooth(0.92, 0.45, edge) * (0.3 + 0.7 * dark) * smooth(1.0, 0.82, np.maximum(np.abs(u), np.abs(v)))
    save(im, alpha, 'pillars')

pillars()
