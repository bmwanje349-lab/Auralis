"""Renders the pictures for the Aurum, Cassette and Aurora app themes.
Run: python3 tools/app-art/premium.py app/src/main/res/drawable-nodpi"""
import os, sys
import numpy as np
from PIL import Image, ImageDraw
from scipy.ndimage import gaussian_filter, gaussian_filter1d, zoom

OUT = sys.argv[1]
os.makedirs(OUT, exist_ok=True)
rng = np.random.default_rng(7)

def noise(h, w, sy, sx):
    n = rng.random((h // sy + 4, w // sx + 4))
    return zoom(n, (sy, sx), order=3)[:h, :w]

def rgb(c): return np.array([int(c[i:i+2], 16) for i in (0, 2, 4)], float)

def ramp(t, stops):
    xs = [s[0] for s in stops]
    cs = np.array([rgb(s[1]) for s in stops])
    return np.dstack([np.interp(t, xs, cs[:, i]) for i in range(3)])

def save(name, a, alpha=None, q=88):
    im = Image.fromarray(np.clip(a, 0, 255).astype(np.uint8), 'RGB')
    if alpha is not None:
        im.putalpha(Image.fromarray((np.clip(alpha, 0, 1) * 255).astype(np.uint8)))
    im.save(f'{OUT}/{name}.webp', quality=q, method=6)

def vignette(a, k):
    h, w = a.shape[:2]
    y, x = np.mgrid[0:h, 0:w]
    d = ((x / w - .5) * 1.5) ** 2 + ((y / h - .36) * 1.15) ** 2
    return a * np.clip(1 - k * d, .15, 1)[..., None]

def disc(n, r):
    y, x = np.mgrid[0:n, 0:n] - (n - 1) / 2
    d = np.hypot(x, y)
    return d, np.arctan2(y, x), np.clip(r - d + .5, 0, 1)

W, H = 720, 1560

def walnut():
    y, x = np.mgrid[0:H, 0:W].astype(float)
    warp = (noise(H, W, 260, 180) - .5) * 190 + (noise(H, W, 70, 60) - .5) * 26
    rings = (np.sin((x + warp) / 23 + noise(H, W, 400, 40) * 9) * .5 + .5) ** 2.2
    fine = gaussian_filter1d(rng.random((H, W)), 22, axis=0)
    fine = (fine - fine.mean()) / fine.std()
    t = np.clip(.30 + rings * .34 + fine * .07 + (noise(H, W, 300, 110) - .5) * .45, 0, 1)
    a = ramp(t, [(0, '0b0604'), (.45, '22120a'), (.75, '3a2011'), (1, '573219')])
    glow = np.exp(-(((x - W * .5) / 430) ** 2 + ((y - H * .28) / 520) ** 2))
    a = a * (.62 + .55 * glow[..., None])
    a[int(H * .5):] *= np.linspace(1, .55, H - int(H * .5))[:, None, None]
    save('bg_aurum', vignette(a, .55), q=82)

def vinyl():
    n = 900
    d, th, al = disc(n, 449)
    r = d / 449
    groove = gaussian_filter1d(rng.random(700), 1.1)
    g = np.interp(r * 699, np.arange(700), (groove - groove.mean()) / groove.std())
    v = 13 + g * 4.5
    for band in (.71, .84): v += np.where(np.abs(r - band) < .006, 9, 0)
    v = np.where(r > .955, 17, v)
    v = np.where(r < .60, 11, v)
    v += np.where(np.abs(r - .985) < .006, 26, 0)
    save('vinyl', np.dstack([v * 1.04, v, v * .98]), al, 90)
    g2 = np.interp(r * 699, np.arange(700), gaussian_filter1d(rng.random(700), .6))
    lobe = np.exp(-(np.angle(np.exp(1j * (th + 2.30))) / .30) ** 2) + .75 * np.exp(-(np.angle(np.exp(1j * (th - .84))) / .36) ** 2)
    s = lobe * (.16 + .34 * g2) * np.clip((r - .60) / .05, 0, 1) * np.clip((.975 - r) / .02, 0, 1)
    save('vinyl_sheen', np.dstack([np.full_like(r, 255), np.full_like(r, 232), np.full_like(r, 204)]), s * al, 90)

def metal(n, base, hi, name):
    R = n / 2 - 14
    d, th, al = disc(n, R)
    r = d / R
    spun = np.interp(r * 599, np.arange(600), gaussian_filter1d(rng.random(600), .7))
    light = .5 + .5 * np.cos(2 * (th + 2.2))
    face = ramp(np.clip(.18 + .62 * light ** 1.6 + (spun - .5) * .5, 0, 1), base)
    y, x = np.mgrid[0:n, 0:n] - (n - 1) / 2
    rim = ramp(np.clip(.5 + np.clip((-x - y) / (R * 1.414), -1, 1) * .75, 0, 1), hi)
    a = np.where((r > .86)[..., None], rim, face)
    a *= (1 - .45 * np.exp(-((r - .86) / .018) ** 2))[..., None]
    shadow = np.roll(gaussian_filter(al, 7), 8, axis=0) * .55
    out_a = al + shadow * (1 - al)
    save(name, a * (al / np.maximum(out_a, 1e-6))[..., None], out_a, 92)

def gunmetal():
    y, x = np.mgrid[0:H, 0:W].astype(float)
    streak = gaussian_filter1d(rng.random((H, W)), 38, axis=1)
    streak = (streak - streak.mean()) / streak.std()
    light = np.exp(-((y - H * .22) / 420) ** 2) + .35 * np.exp(-((y - H * .86) / 300) ** 2)
    v = 21 + 24 * light + streak * 3.2
    save('bg_deck', vignette(np.dstack([v * .98, v, v * 1.05]), .4), q=82)

def cassette():
    S = 2
    cw, ch = 1000 * S, 640 * S
    def mask(box, rad):
        m = Image.new('L', (cw, ch), 0)
        ImageDraw.Draw(m).rounded_rectangle([v * S for v in box], rad * S, fill=255)
        return np.asarray(m, float) / 255
    y, x = np.mgrid[0:ch, 0:cw].astype(float)
    grain = gaussian_filter(rng.random((ch, cw)), 1) - .5
    body = mask((6, 6, 994, 634), 36)
    a = ramp(y / ch, [(0, '3b3d42'), (.08, '26282c'), (1, '17181b')]) + grain[..., None] * 16
    def paint(m, col):
        nonlocal a
        a = a * (1 - m[..., None]) + col * m[..., None]
    paint(np.clip(body - np.roll(body, 4, axis=0), 0, 1) * .8, rgb('9a9da5'))
    label = mask((52, 46, 948, 500), 22)
    paint(label, ramp(y / ch, [(0, 'f3ead8'), (1, 'e4d7bd')]) + grain[..., None] * 24)
    paint(mask((52, 138, 948, 166), 0) * label, rgb('b4532a'))
    paint(mask((52, 174, 948, 188), 0) * label, rgb('d98a3d'))
    paint(mask((52, 196, 948, 202), 0) * label, rgb('e8b866'))
    for ly in (88, 124): paint(mask((150, ly, 900, ly + 2), 0), rgb('a99a80'))
    paint(mask((196, 232, 804, 440), 104), ramp(y / ch, [(.35, '0e0f11'), (.7, '2b2d31')]))
    foot = Image.new('L', (cw, ch), 0)
    ImageDraw.Draw(foot).polygon([(p * S, q * S) for p, q in ((196, 634), (246, 520), (754, 520), (804, 634))], fill=255)
    paint(np.asarray(foot, float) / 255, ramp(y / ch, [(.8, '34363b'), (1, '1d1e22')]) + grain[..., None] * 14)
    for hx, hy, hr in ((300, 588, 19), (700, 588, 19), (410, 602, 11), (590, 602, 11)):
        paint(mask((hx - hr, hy - hr, hx + hr, hy + hr), hr), rgb('050506'))
    for sx, sy in ((30, 30), (970, 30), (30, 610), (970, 610), (500, 545)):
        d = np.hypot(x - sx * S, y - sy * S) / S
        paint(np.clip(14 - d, 0, 1), ramp(np.clip((x - y - (sx - sy) * S) / 60 + .5, 0, 1), [(0, '55585f'), (1, 'd5d8de')]))
        slot = np.clip(2.2 - np.abs((x - sx * S) - (y - sy * S)) / S / 1.414, 0, 1) * np.clip(10 - d, 0, 1)
        paint(slot, rgb('1b1c1f'))
    hole = mask((232, 258, 768, 414), 78)
    glare = np.clip(1 - np.abs((x - y * .9) / S - 260) / 46, 0, 1) * hole * .13
    a = a * (1 - hole[..., None]) + 255 * hole[..., None]
    alpha = np.maximum(body * (1 - hole), glare)
    im = Image.fromarray(np.clip(a, 0, 255).astype(np.uint8))
    im.putalpha(Image.fromarray((alpha * 255).astype(np.uint8)))
    im.resize((1000, 640), Image.LANCZOS).save(f'{OUT}/cassette_shell.webp', quality=92, method=6)

def aurora():
    y, x = np.mgrid[0:H, 0:W].astype(float)
    a = ramp(y / H, [(0, '02040d'), (.35, '061126'), (.66, '0a2234'), (1, '02060c')])
    def curtain(base, amp, freq, phase, tall, low, high, power):
        nonlocal a
        warp = (noise(1, W + 8, 1, 90)[0][:W] - .5) * 2
        edge = base + amp * np.sin(x[0] / freq + phase) + warp * 46
        rays = gaussian_filter1d(rng.random(W), 2.2)
        rays = (rays - rays.min()) / np.ptp(rays)
        k = (.25 + .75 * rays ** 1.5) * (.25 + 1.1 * noise(1, W + 8, 1, 70)[0][:W])
        up = edge[None, :] - y
        body = np.where(up >= 0, np.exp(-up / (tall * (.5 + rays[None, :]))), np.exp(-(up / 48) ** 2))
        col = ramp(np.clip(up / (tall * 1.7), 0, 1), [(0, low), (1, high)])
        light = gaussian_filter(body * k[None, :], (2, 1.2)) * power
        a = 255 - (255 - a) * (1 - np.clip(col / 255 * light[..., None], 0, .97))
    curtain(500, 62, 205, .6, 190, '35f0a8', '5a46d8', .95)
    curtain(300, 44, 150, 2.6, 130, '2fd9c8', '8a4fe0', .5)
    curtain(700, 30, 240, 4.1, 110, '1fbf8c', '2a5fb0', .42)
    a = 255 - (255 - a) * (1 - np.clip(gaussian_filter(a, (26, 26, 0)) / 255 * .25, 0, 1))
    stars = np.zeros((H, W))
    for _ in range(620):
        sx, sy = rng.integers(0, W), int(rng.random() ** 1.6 * H * .7)
        stars[sy, sx] = rng.random() ** 3 * 520
    a += gaussian_filter(stars, .7)[..., None]
    shore = int(H * .655)
    ridge = np.interp(x[0], np.linspace(0, W, 15), shore - 46 - rng.random(15) * 92) - 16 * noise(1, W + 8, 1, 22)[0][:W] - 6 * noise(1, W + 8, 1, 5)[0][:W]
    land = np.clip(y - ridge[None, :], 0, 1) * (y < shore)
    a = a * (1 - land[..., None]) + rgb('030913') * land[..., None]
    n = H - shore
    refl = a[shore - n:shore][::-1].copy()
    shift = ((noise(n, W, 3, 60) - .5) * np.linspace(2, 30, n)[:, None]).astype(int)
    refl = refl[np.arange(n)[:, None], np.clip(np.arange(W)[None, :] + shift, 0, W - 1)]
    ripple = 1 + (noise(n, W, 4, 110) - .5) * .55
    fade = np.linspace(.62, .14, n)[:, None]
    a[shore:] = refl * (fade * ripple)[..., None] + rgb('020810') * (1 - fade)[..., None]
    save('bg_aurora', a, q=86)

walnut(); vinyl(); gunmetal(); cassette(); aurora()
metal(360, [(0, '6d4a17'), (.4, 'b8893a'), (.75, 'e8c577'), (1, 'fff0c4')], [(0, '4a300d'), (.55, 'c99a46'), (1, 'fff3cf')], 'knob_brass')
metal(360, [(0, '55595f'), (.4, '969ba3'), (.75, 'cfd3d9'), (1, 'ffffff')], [(0, '2c2f34'), (.55, 'a7abb2'), (1, 'ffffff')], 'knob_steel')
