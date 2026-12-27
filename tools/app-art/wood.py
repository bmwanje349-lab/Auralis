"""Draws Aurum's wooden tonearm, its base, rest and shadow, and the grain used for icons and headings.
Run: python3 tools/app-art/wood.py app/src/main/res/drawable-nodpi"""
import sys, numpy as np
from PIL import Image, ImageFilter
OUT = sys.argv[1]
S, SS = 960, 2                       # the record view's side in picture pixels, and supersampling
N = S * SS
AX0, AY0, AX1, AY1 = 0.60, 0.0, 1.0, 0.85   # the crop of the view that holds the arm

def noise(x, y, seed):
    g = np.random.default_rng(seed).random((256, 256)).astype(np.float32)
    xi = np.floor(x).astype(int); yi = np.floor(y).astype(int)
    fx = x - xi; fy = y - yi
    fx = fx * fx * (3 - 2 * fx); fy = fy * fy * (3 - 2 * fy)
    a = g[xi % 256, yi % 256]; b = g[(xi + 1) % 256, yi % 256]
    c = g[xi % 256, (yi + 1) % 256]; d = g[(xi + 1) % 256, (yi + 1) % 256]
    return (a * (1 - fx) + b * fx) * (1 - fy) + (c * (1 - fx) + d * fx) * fy

# dark vein, body, light flame
OLIVE = ((74, 36, 14), (170, 101, 46), (232, 176, 104))
WALNUT = ((38, 18, 8), (104, 58, 30), (170, 108, 60))
EBONY = ((12, 6, 4), (44, 24, 15), (100, 62, 40))
MAPLE = ((168, 112, 58), (226, 182, 118), (252, 226, 176))
BRASS = ((92, 60, 16), (196, 152, 70), (255, 236, 180))

def wood(across, along, tone, seed, scale=1.0):
    """Grain running along [along]; [across] is measured over it. Both in view fractions."""
    d, m, l = (np.array(t, np.float32) for t in tone)
    if tone == BRASS:     # metal: smooth, only faintly brushed
        return m + (l - m) * ((noise(along * 25, across * 200, seed) - 0.5) * 0.35)[..., None]
    warp = noise(along * 9 * scale, across * 14 * scale, seed) * 2.4 + noise(along * 30, across * 40, seed + 1) * 0.6
    vein = (0.5 + 0.5 * np.sin((across * 170 * scale + warp * 3.2) * 2)) ** 5
    fleck = noise(along * 70, across * 620, seed + 2)
    flame = noise(along * 38, across * 22, seed + 3)
    col = m + (l - m) * np.clip((flame - 0.45) * 1.7, 0, 1)[..., None]
    return col + (d - col) * np.clip(vein * 0.75 + (fleck - 0.62) * 1.6, 0, 1)[..., None]

def shade(col, nx, ny, nz, gloss=0.55, power=28):
    L = np.array((-0.55, -0.50, 0.67), np.float32); L /= np.linalg.norm(L)
    diff = np.clip(nx * L[0] + ny * L[1] + nz * L[2], 0, 1)
    H = L + (0, 0, 1); H /= np.linalg.norm(H)
    spec = np.clip(nx * H[0] + ny * H[1] + nz * H[2], 0, 1) ** power
    rim = np.clip(nx * 0.6 + ny * 0.5, 0, 1) * (1 - nz)          # warm bounce off the deck
    out = col * (0.30 + 0.92 * diff)[..., None] + np.array((255, 232, 196), np.float32) * (spec * gloss)[..., None]
    return np.clip(out + np.array((80, 44, 16), np.float32) * rim[..., None], 0, 255)

class Layer:
    def __init__(self, box):
        x0, y0, x1, y1 = (int(round(v * N)) for v in box)
        self.x = (np.arange(x0, x1, dtype=np.float32)[None, :] + 0.5) / N * np.ones((y1 - y0, 1), np.float32)
        self.y = (np.arange(y0, y1, dtype=np.float32)[:, None] + 0.5) / N * np.ones((1, x1 - x0), np.float32)
        self.rgb = np.zeros(self.x.shape + (3,), np.float32)
        self.a = np.zeros(self.x.shape, np.float32)

    def put(self, cover, col, ao=0.0):
        cover = np.clip(cover, 0, 1)
        if ao:   # soft contact shadow onto whatever is already underneath
            soft = Image.fromarray((cover * 255).astype(np.uint8)).filter(ImageFilter.GaussianBlur(ao * N))
            self.rgb *= (1 - 0.55 * np.asarray(soft, np.float32) / 255 * (1 - cover))[..., None]
        na = cover + self.a * (1 - cover)
        self.rgb = (col * cover[..., None] + self.rgb * (self.a * (1 - cover))[..., None]) / np.maximum(na, 1e-6)[..., None]
        self.a = na

    def rod(self, pts, radii, tone, seed, gloss=0.55, flat=1.0, ao=0.006, power=28, caps=True):
        """A turned rod along a polyline, with a radius at each point."""
        best = np.full(self.x.shape, 1e9, np.float32)
        q, off, px, py, rad = (np.zeros_like(best) for _ in range(5))
        run = 0.0
        for i in range(len(pts) - 1):
            (ax, ay), (bx, by) = pts[i], pts[i + 1]
            dx, dy = bx - ax, by - ay; ln = float(np.hypot(dx, dy))
            t = np.clip(((self.x - ax) * dx + (self.y - ay) * dy) / ln ** 2, 0, 1)
            ex = self.x - (ax + dx * t); ey = self.y - (ay + dy * t)
            d = np.hypot(ex, ey); r = radii[i] + (radii[i + 1] - radii[i]) * t
            m = d - r < best
            best[m] = (d - r)[m]; rad[m] = r[m]
            q[m] = (run + t * ln)[m]
            off[m] = ((-(self.x - ax) * dy + (self.y - ay) * dx) / ln)[m]
            px[m] = (ex / np.maximum(d, 1e-6))[m]; py[m] = (ey / np.maximum(d, 1e-6))[m]
            run += ln
        k = np.clip((best + rad) / rad, 0, 1) * flat
        nz = np.sqrt(1 - np.clip(k, 0, 0.985) ** 2)
        cover = -best * N + 0.5
        if not caps:          # cut both ends square
            for (ex0, ey0), (ex1, ey1) in ((pts[0], pts[1]), (pts[-1], pts[-2])):
                ix, iy = ex1 - ex0, ey1 - ey0; il = float(np.hypot(ix, iy))
                cover = np.minimum(cover, ((self.x - ex0) * ix + (self.y - ey0) * iy) / il * N + 0.5)
        col = shade(wood(np.arcsin(np.clip(off / rad, -1, 1)) * rad, q, tone, seed), px * k, py * k, nz, gloss, power)
        self.put(cover, col, ao)

    def band(self, c, axis, half_len, radius, tone=BRASS, ao=0.003):
        """A ferrule: a short flat-ended collar around a rod."""
        ux, uy = axis; n = np.hypot(ux, uy); ux /= n; uy /= n
        self.rod([(c[0] - ux * half_len, c[1] - uy * half_len), (c[0] + ux * half_len, c[1] + uy * half_len)],
                 [radius, radius], tone, 91, 0.9, 1.0, ao, 40, caps=False)

    def dome(self, cx, cy, r, tone, seed, bevel=0.35, rings=True, gloss=0.45, ao=0.007, power=30):
        """A turned boss seen from above, with its growth rings and a rounded edge."""
        dx = self.x - cx; dy = self.y - cy; d = np.hypot(dx, dy)
        ux = dx / np.maximum(d, 1e-6); uy = dy / np.maximum(d, 1e-6)
        k = np.clip((d / r - (1 - bevel)) / bevel, 0, 0.98)
        tilt = k + 0.10 * (d / r) * (1 - k)
        if rings:
            tilt = tilt + 0.16 * np.sin(d / r * 34) * ((d / r > 0.35) & (d / r < 0.6))
        nz = np.sqrt(np.clip(1 - tilt ** 2, 0.03, 1))
        col = wood(dx * 0.8 + dy * 0.25, dy - dx * 0.2, tone, seed)
        self.put((r - d) * N + 0.5, shade(col, ux * tilt, uy * tilt, nz, gloss, power), ao)

    def image(self):
        out = np.dstack((np.clip(self.rgb, 0, 255), self.a * 255)).astype(np.uint8)
        im = Image.fromarray(out, "RGBA")
        return im.resize((im.width // SS, im.height // SS), Image.LANCZOS)

PX, PY = 0.887, 0.173

# The arm, in the playing position: counterweight stub and turned walnut counterweight with brass rings.
arm = Layer((AX0, AY0, AX1, AY1))
arm.rod([(PX, PY), (PX, 0.050)], [0.015, 0.015], BRASS, 3, 0.9, power=40)
arm.rod([(PX, 0.118), (PX, 0.108), (PX, 0.098)], [0.046, 0.056, 0.060], EBONY, 4, caps=False)
arm.rod([(PX, 0.100), (PX, 0.040)], [0.064, 0.064], WALNUT, 11, 0.5, caps=False)
arm.rod([(PX, 0.042), (PX, 0.030), (PX, 0.022)], [0.062, 0.052, 0.036], EBONY, 5, ao=0, caps=False)
for y, h, r in ((0.098, 0.0045, 0.0665), (0.043, 0.0045, 0.0665), (0.082, 0.0014, 0.0650)):
    arm.band((PX, y), (0, 1), h, r)
arm.dome(PX, 0.022, 0.009, BRASS, 6, 0.6, False, 0.9, 0.002)
# the wand: one piece of bent olive wood, tapering toward the head
bez = [((1 - t) ** 2 * 0.883 + 2 * t * (1 - t) * 0.881 + t * t * 0.766,
        (1 - t) ** 2 * 0.400 + 2 * t * (1 - t) * 0.556 + t * t * 0.682) for t in np.linspace(0, 1, 14)]
path = [(PX, PY)] + bez
arm.rod(path, list(np.linspace(0.027, 0.0205, len(path))), OLIVE, 21, 0.62, ao=0.008)
for c, axis, h, r in (((0.8852, 0.262), (-0.02, 1), 0.012, 0.0305), ((0.8840, 0.335), (-0.02, 1), 0.003, 0.0280),
                      ((0.8816, 0.455), (-0.03, 1), 0.003, 0.0262)):
    arm.band(c, axis, h, r)
# headshell, turned toward the spindle so it lies along the groove
a, b = (0.771, 0.678), (0.681, 0.740)
ux, uy = b[0] - a[0], b[1] - a[1]; n = np.hypot(ux, uy); ux /= n; uy /= n
def at(t, side=0.0):
    return (a[0] + ux * t - uy * side, a[1] + uy * t + ux * side)
arm.rod([at(0.052, -0.030), at(0.060, -0.064), at(0.082, -0.074)], [0.0075, 0.0065, 0.0085], BRASS, 8, 0.9, ao=0.003)
arm.rod([at(0.016), at(0.040), at(0.098), at(0.114)], [0.027, 0.040, 0.034, 0.022], WALNUT, 31, 0.6, flat=0.82)
arm.rod([at(0.036), at(0.094)], [0.0075, 0.0055], MAPLE, 41, 0.5, ao=0.002)
arm.band(at(0.012), (ux, uy), 0.013, 0.031)
arm.band(at(-0.004), (ux, uy), 0.004, 0.027, EBONY)
for side in (-0.019, 0.019):
    arm.dome(*at(0.058, side), 0.0062, BRASS, 12, 0.7, False, 0.9, 0.0015)
arm.rod([at(0.100), at(0.120)], [0.017, 0.012], EBONY, 51, 0.5, ao=0.002)
# pivot: brass gimbal yoke and a domed walnut cap
arm.dome(PX, PY, 0.062, BRASS, 61, 0.45, True, 0.8, 0.01, 40)
arm.dome(PX, PY, 0.047, WALNUT, 62, 0.5, True, 0.55)
for dx in (-0.0545, 0.0545):
    arm.dome(PX + dx, PY, 0.008, BRASS, 63, 0.8, False, 1.0, 0.002)
arm.dome(PX, PY, 0.014, BRASS, 64, 0.8, False, 1.0, 0.003)
arm_img = arm.image()
arm_img.save(OUT + "/wood_arm.webp", quality=94, method=6)

alpha = arm_img.getchannel("A").resize((arm_img.width // 2, arm_img.height // 2), Image.LANCZOS)
alpha = alpha.filter(ImageFilter.GaussianBlur(0.011 * S / 2)).point(lambda v: int(v * 0.62))
shadow = Image.new("RGBA", alpha.size, (8, 3, 0, 0)); shadow.putalpha(alpha)
shadow.save(OUT + "/wood_arm_shadow.webp", quality=90, method=6)

base = Layer((PX - 0.12, PY - 0.12, PX + 0.12, PY + 0.12))
base.dome(PX, PY, 0.108, EBONY, 71, 0.16, False, 0.4, 0.008)
base.dome(PX, PY, 0.098, BRASS, 72, 0.18, False, 0.8, 0.004, 40)
base.dome(PX, PY, 0.088, WALNUT, 73, 0.22, True, 0.4, 0.004)
for i in range(3):
    ang = np.radians(150 + i * 62)
    base.dome(PX + 0.076 * np.cos(ang), PY + 0.076 * np.sin(ang), 0.0062, BRASS, 74, 0.8, False, 0.9, 0.0015)
base.image().save(OUT + "/wood_arm_base.webp", quality=94, method=6)

rest = Layer((0.0, 0.0, 0.10, 0.10))
rest.dome(0.05, 0.05, 0.033, WALNUT, 81, 0.4, True, 0.5)
rest.dome(0.05, 0.05, 0.019, BRASS, 82, 0.55, False, 0.9, 0.004)
rest.dome(0.05, 0.05, 0.010, EBONY, 83, 0.5, False, 0.3, 0.002)
rest.image().save(OUT + "/wood_arm_rest.webp", quality=94, method=6)

# Maple for icons and headings: light enough to be tinted darker.
g = Layer((0.0, 0.0, 0.20, 0.20))
col = wood(g.y + g.x * 0.12, g.x, ((168, 112, 60), (230, 188, 126), (255, 234, 192)), 101, 0.85)
g.put(np.ones_like(g.a), col)
g.image().convert("RGB").save(OUT + "/wood_grain.webp", quality=92, method=6)

def turned(layer, cx, cy, r0, r1, tone, seed, gloss=0.45, ao=0.004):
    """A lathe-turned ring with a half-round section, its grain running round it."""
    dx = layer.x - cx; dy = layer.y - cy; d = np.hypot(dx, dy)
    ux = dx / np.maximum(d, 1e-6); uy = dy / np.maximum(d, 1e-6)
    tilt = np.clip((d - r0) / (r1 - r0) * 2 - 1, -0.97, 0.97)
    nz = np.sqrt(1 - tilt ** 2)
    col = wood(d, np.arctan2(dy, dx) * 0.5 * r1 + 1.0, tone, seed)
    layer.put(np.minimum((r1 - d) * N, (d - r0) * N) + 0.5, shade(col, ux * tilt, uy * tilt, nz, gloss), ao)

# A round picture frame: a broad walnut moulding, an olive bead and a brass lip.
fr = Layer((0.0, 0.0, 0.5, 0.5))
turned(fr, .25, .25, .212, .250, WALNUT, 111)
turned(fr, .25, .25, .206, .222, OLIVE, 112, 0.55)
turned(fr, .25, .25, .200, .208, BRASS, 113, 0.9)
for k in range(4):
    a = np.pi / 2 * k
    fr.dome(.25 + .233 * np.cos(a), .25 + .233 * np.sin(a), .0075, BRASS, 114, 0.8, False, 1.0, 0.002)
fr.image().save(OUT + "/wood_frame.webp", quality=93, method=6)

# The play button: a turned maple knob in a brass collar.
kn = Layer((0.0, 0.0, 0.3, 0.3))
kn.dome(.15, .15, .148, WALNUT, 121, 0.2, False, 0.4, 0)
turned(kn, .15, .15, .122, .140, BRASS, 122, 0.9)
kn.dome(.15, .15, .123, OLIVE, 123, 0.3, True, 0.4)
kn.image().save(OUT + "/wood_knob.webp", quality=93, method=6)

# Raw planed wood, matte: growth lines, open pores, broad colour bands and two small knots.
from PIL import ImageDraw
G = np.random.default_rng(29)

def raw_wood(w=768, h=384):
    r = np.random.default_rng(5)
    x = np.arange(w, dtype=np.float32)[None, :] * np.ones((h, 1), np.float32)
    y = np.arange(h, dtype=np.float32)[:, None] * np.ones((1, w), np.float32)
    v = y + (noise(x / 150, y / 90, 201) - 0.5) * 46 + (noise(x / 45, y / 30, 202) - 0.5) * 9
    for kx, ky, kr in ((180, 110, 15), (560, 290, 11)):
        d2 = ((x - kx) / 3.2) ** 2 + (y - ky) ** 2
        v += np.sign(y - ky) * kr * 1.6 * np.exp(-d2 / (kr * kr * 3))
    col = np.array((204, 150, 88), np.float32) * np.ones((h, w, 1), np.float32)
    col += ((noise(x / 260, v / 38, 203) - 0.5) * 2)[..., None] * np.array((34, 28, 18), np.float32)
    lines = np.zeros((h, w), np.float32)
    at = 0.0
    while at < h + 40:
        at += r.uniform(9, 30); wide = r.uniform(1.0, 3.6); dark = r.uniform(0.35, 0.9)
        t = v - at
        lines += dark * np.where(t < 0, np.exp(-(t / (wide * 2.6)) ** 2), np.exp(-(t / (wide * 0.7)) ** 2))
    col += np.clip(lines, 0, 1)[..., None] * (np.array((112, 64, 28), np.float32) - col)
    pores = np.clip((noise(x / 7, v / 1.3, 204) - 0.70) * 5, 0, 1)
    col += (pores * 0.55)[..., None] * (np.array((98, 58, 28), np.float32) - col)
    col += ((noise(x / 2.0, v / 1.1, 205) - 0.5) * 24)[..., None]
    for kx, ky, kr in ((180, 110, 15), (560, 290, 11)):
        k = np.clip(1.4 - np.hypot((x - kx) / 1.9, y - ky) / kr * 1.2, 0, 1) * 0.9
        col += k[..., None] * (np.array((82, 44, 20), np.float32) - col)
    return Image.fromarray(np.clip(col, 0, 255).astype(np.uint8), "RGB")
raw_wood().save(OUT + "/wood_raw.webp", quality=90, method=6)

def nail(s=64):
    """A forged iron nail head with rust bleeding into the wood round it."""
    p = (np.arange(s, dtype=np.float32) + 0.5) / s * 2 - 1
    x = p[None, :] * np.ones((s, 1), np.float32); y = p[:, None] * np.ones((1, s), np.float32)
    d = np.hypot(x, y); r = 0.56
    rgba = np.zeros((s, s, 4), np.float32)
    rgba[..., :3] = (52, 22, 6); rgba[..., 3] = np.clip(1 - (d - r) / 0.42, 0, 1) * 170
    nx, ny = x / r * 0.8, y / r * 0.8
    nz = np.sqrt(np.clip(1 - nx * nx - ny * ny, 0, 1))
    light = np.clip(-0.55 * nx - 0.55 * ny + 0.62 * nz, 0, 1)
    metal = np.array((96, 86, 78), np.float32) * (0.25 + light)[..., None] + (light ** 9 * 150)[..., None]
    metal += ((noise(x * 7, y * 7, 311) - 0.5) * 60)[..., None]
    m = np.clip((r - d) * s / 2, 0, 1)[..., None]
    rgba[..., :3] = rgba[..., :3] * (1 - m) + metal * m
    rgba[..., 3] = np.maximum(rgba[..., 3], m[..., 0] * 255)
    return Image.fromarray(np.clip(rgba, 0, 255).astype(np.uint8), "RGBA")
nail().save(OUT + "/wood_nail.webp", quality=95, method=6)

def wear(kind, w=384, h=128):
    """Damage laid over a block: scratches, splits running in from the ends, or dark patches."""
    k = 3
    im = Image.new("RGBA", (w * k, h * k)); d = ImageDraw.Draw(im)
    def jag(pts, width, fill):
        d.line([(px * k, py * k) for px, py in pts], fill=fill, width=max(1, int(width * k)))
    if kind == "scratch":
        for _ in range(16):
            sx, sy, ln, sl = G.uniform(0, w), G.uniform(8, h - 8), G.uniform(20, 120), G.uniform(-0.45, 0.25)
            jag([(sx, sy + 1.5), (sx + ln, sy + ln * sl + 1.5)], 1.2, (40, 16, 0, 140))
            jag([(sx, sy), (sx + ln, sy + ln * sl)], 1.0, (255, 214, 170, int(G.uniform(70, 150))))
    elif kind == "crack":
        for sx, sy, dx in ((0, h * 0.42, 1), (w, h * 0.66, -1)):
            pts = [(sx, sy)]
            for i in range(11 if dx > 0 else 7):
                pts.append((pts[-1][0] + dx * G.uniform(10, 20), pts[-1][1] + G.uniform(-7, 7)))
            for i in range(len(pts) - 1):
                wd = 6.5 * (1 - i / len(pts)) + 0.6
                jag([(pts[i][0], pts[i][1] + wd * .7), (pts[i + 1][0], pts[i + 1][1] + wd * .7)], 1.2, (255, 200, 150, 110))
                jag(pts[i:i + 2], wd, (22, 7, 0, 240))
            jag([pts[3], (pts[3][0] + dx * 22, pts[3][1] - 15), (pts[3][0] + dx * 40, pts[3][1] - 18)], 1.4, (30, 10, 0, 220))
    im = im.resize((w, h), Image.LANCZOS)
    if kind == "stain":
        x = np.arange(w, dtype=np.float32)[None, :] * np.ones((h, 1), np.float32)
        y = np.arange(h, dtype=np.float32)[:, None] * np.ones((1, w), np.float32)
        v = noise(x / 46 + noise(x / 14, y / 14, 321) * 1.3, y / 30 + noise(x / 18, y / 12, 322), 323)
        a = np.clip((v - 0.48) * 3.2, 0, 1) * 125 + np.clip((noise(x / 4, y / 3, 324) - 0.76) * 6, 0, 1) * 120
        rgba = np.zeros((h, w, 4), np.uint8); rgba[..., :3] = (36, 14, 4); rgba[..., 3] = np.clip(a, 0, 180)
        im = Image.fromarray(rgba, "RGBA")
    return im
for kind in ("scratch", "crack", "stain"):
    wear(kind).save(OUT + "/wood_%s.webp" % kind, quality=92, method=6)
