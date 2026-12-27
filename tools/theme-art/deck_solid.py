# Lit renders for the Cassette theme: the tape shell, the glass over its label, and the metal blocks on Home.
import sys, numpy as np
from PIL import Image, ImageDraw, ImageFilter
from scipy.ndimage import distance_transform_edt as edt, gaussian_filter as blur, zoom

OUT = sys.argv[1]
S = 1.6
W, H = 1600, 1024
rng = np.random.default_rng(11)
L = np.array([-0.45, -0.65, 0.61]); L /= np.linalg.norm(L)
HALF = L + [0, 0, 1]; HALF /= np.linalg.norm(HALF)
yy, xx = np.mgrid[0:H, 0:W].astype(float)

def shape(size, draw):
    m = Image.new('L', (size[0] * 2, size[1] * 2))
    draw(ImageDraw.Draw(m), 2)
    return np.array(m.resize(size, Image.LANCZOS), float) / 255

def rr(box, r, size=(W, H), s=S):
    return shape(size, lambda d, a: d.rounded_rectangle([v * s * a for v in box], r * s * a, fill=255))

def disc(cx, cy, r, size=(W, H), s=S):
    return shape(size, lambda d, a: d.ellipse([(cx - r) * s * a, (cy - r) * s * a, (cx + r) * s * a, (cy + r) * s * a], fill=255))

def height(mask, bevel):
    t = np.clip(edt(mask > 0.5) / bevel, 0, 1)
    return blur(np.sqrt(1 - (1 - t) ** 2) * bevel, 1.0)

def light(z, gloss, sharp):
    gy, gx = np.gradient(z)
    n = np.dstack([-gx, -gy, np.ones_like(z)]); n /= np.linalg.norm(n, axis=2, keepdims=True)
    return np.clip(n @ L, 0, 1), np.clip(n @ HALF, 0, 1) ** sharp * gloss

def paint(img, mask, colour, bevel=0.0, gloss=0.0, sharp=30, ambient=0.45, texture=None, sink=False):
    c = np.ones(mask.shape + (3,)) * np.array(colour, float)
    if texture is not None: c = c * texture[..., None]
    if bevel:
        z = height(mask, bevel)
        d, sp = light(-z if sink else z, gloss, sharp)
        c = c * (ambient + (1 - ambient) * d / L[2])[..., None] + 255 * sp[..., None]
    a = mask[..., None]
    img[..., :3] = img[..., :3] * (1 - a) + np.clip(c, 0, 255) * a
    img[..., 3] = np.maximum(img[..., 3], mask * 255)

def shade(img, mask, amount, soft, dx=0, dy=0):
    s = np.roll(np.roll(blur(mask, soft), int(dy), 0), int(dx), 1) * amount
    img[..., :3] *= (1 - s * (img[..., 3] > 0))[..., None]

def noise(shape_, amount, scale=1.0):
    return 1 + blur(rng.standard_normal(shape_), scale) * amount

def screw(img, cx, cy, r, turn, s=S):
    size = (img.shape[1], img.shape[0])
    hole = disc(cx, cy, r * 1.35, size, s)
    paint(img, hole, (14, 14, 15), r * s * 0.35, sink=True)
    head = disc(cx, cy, r, size, s)
    y, x = np.mgrid[0:size[1], 0:size[0]]
    ang = np.arctan2(y - cy * s, x - cx * s)
    tex = 1 + 0.22 * np.cos(2 * (ang - 2.2)) + 0.07 * np.cos(9 * ang)
    paint(img, head, (176, 178, 182), r * s * 0.55, 0.7, 18, 0.4, tex)
    for a in (turn, turn + 90):
        def arm(d, k, a=a):
            u, v = np.cos(np.radians(a)) * r * 0.62, np.sin(np.radians(a)) * r * 0.62
            d.line([((cx - u) * s * k, (cy - v) * s * k), ((cx + u) * s * k, (cy + v) * s * k)], fill=255, width=int(r * 0.26 * s * k))
        paint(img, shape(size, arm) * head, (46, 46, 50), 3, 0.3, 12, 0.5, sink=True)

def save(img, name, q=90, width=None):
    p = Image.fromarray(np.clip(img, 0, 255).astype(np.uint8), 'RGBA')
    if width: p = p.resize((width, p.height * width // p.width), Image.LANCZOS)
    p.save(f'{OUT}/{name}.webp', quality=q, method=6)

# ---- the shell ----
img = np.zeros((H, W, 4))
body = rr((6, 6, 994, 634), 36)
grain = noise((H, W), 0.16, 0.7)
paint(img, body, (46, 47, 52), 22, 0.35, 24, 0.42, grain)
ledge = rr((34, 28, 966, 518), 30)
paint(img, ledge, (34, 35, 39), 9, 0.2, 30, 0.5, grain, sink=True)
paper = rr((52, 46, 948, 500), 22)
shade(img, paper, 0.45, 6, 3, 5)
paint(img, paper, (236, 226, 203), 3, 0.05, 8, 0.8, noise((H, W), 0.09, 0.8))
for t, b, col in ((138, 166, (180, 83, 42)), (174, 188, (218, 138, 58)), (196, 202, (232, 181, 98))):
    paint(img, rr((52, t, 948, b), 0), col, texture=noise((H, W), 0.09, 0.8))
foot = shape((W, H), lambda d, a: d.polygon([(x * S * a, y * S * a) for x, y in ((246, 520), (754, 520), (804, 632), (196, 632))], fill=255))
shade(img, foot, 0.55, 9, 0, -5)
paint(img, foot, (56, 57, 63), 12, 0.35, 30, 0.45, grain)
for cx, cy, r in ((300, 588, 20), (700, 588, 20), (410, 602, 11), (590, 602, 11)):
    paint(img, disc(cx, cy, r + 5), (70, 71, 76), 7, 0.4, 20)
    paint(img, disc(cx, cy, r), (7, 7, 8), r * 0.7, 0.1, 20, sink=True)
# the felt pad and pinch rollers' openings along the very edge
for box in ((452, 612, 548, 634), (232, 616, 262, 634), (738, 616, 768, 634)):
    paint(img, rr(box, 4), (10, 10, 11), 5, sink=True)
paint(img, rr((470, 618, 530, 634), 3), (124, 92, 58), 5, texture=noise((H, W), 0.5, 0.5))
for x in (120, 848):
    paint(img, rr((x, 6, x + 32, 22), 3), (12, 12, 13), 5, sink=True)
for cx, cy, turn in ((30, 30, 25), (970, 30, 70), (30, 610, 50), (970, 610, 12), (500, 545, 38)):
    screw(img, cx, cy, 13, turn)
bezel = rr((197, 233, 803, 440), 103)
shade(img, bezel, 0.5, 7, 2, 6)
paint(img, bezel, (30, 30, 34), 16, 0.55, 40, 0.4, grain)
paint(img, rr((228, 254, 772, 418), 80), (12, 12, 13), 7, 0.2, 30, sink=True)
hole = rr((232, 258, 768, 414), 76)
img[..., 3] *= 1 - hole
save(img, 'cassette_shell', width=1280)

# ---- what lies over the artwork: paper grain, edge shade and the gloss of the plastic ----
over = np.zeros((H, W, 4))
def veil(mask, colour, alpha):
    a = np.clip(mask * alpha, 0, 1)[..., None]
    out = a + over[..., 3:] / 255 * (1 - a)
    over[..., :3] = (np.array(colour, float) * a + over[..., :3] * over[..., 3:] / 255 * (1 - a)) / np.maximum(out, 1e-6)
    over[..., 3:] = out * 255
label = paper * (1 - bezel)
g = blur(rng.standard_normal((H, W)), 0.7)
veil(label * np.clip(g, 0, 2), (255, 250, 235), 0.11)
veil(label * np.clip(-g, 0, 2), (20, 12, 4), 0.13)
veil(label * np.clip(1 - edt(paper > 0.5) / 26, 0, 1), (10, 6, 2), 0.55)
veil(label * np.clip(1 - edt(bezel < 0.5) / 22, 0, 1), (0, 0, 0), 0.5)
slant = xx + yy * 0.9
veil(body * np.exp(-((slant - 560) / 90) ** 2), (255, 255, 255), 0.13)
veil(body * np.exp(-((slant - 730) / 22) ** 2), (255, 255, 255), 0.11)
veil(hole * np.exp(-((slant - 1240) / 60) ** 2), (255, 255, 255), 0.17)
for i in range(21):
    x = 340 + i * 16
    veil(rr((x, 405 if i % 5 == 0 else 409, x + 2, 416), 0), (236, 232, 222), 0.75)
save(over, 'cassette_gloss', 80, 960)

# ---- solid metal blocks for the Home page ----
N = 480
def block(name, base, turn):
    size = (N, N)
    img = np.zeros((N, N, 4))
    face = rr((10, 8, 470, 440), 40, size, 1)
    y, x = np.mgrid[0:N, 0:N]
    # brushed metal: long horizontal scratches, and the broad bands of light such a surface throws back
    lines = zoom(rng.standard_normal((N, 24)), (1, 20), order=1)[:, :N]
    brush = 1 + blur(lines, (0.5, 3)) * 0.11 + blur(rng.standard_normal((N, N)), (0.4, 9)) * 0.14
    t = (x * 0.55 + y) / (N * 1.55)
    bands = 0.82 + 0.36 * np.exp(-((t - 0.22) / 0.14) ** 2) + 0.24 * np.exp(-((t - 0.68) / 0.1) ** 2)
    side = [v * 0.42 for v in base]
    for d in range(30, 0, -1):
        m = rr((10, 8 + d, 470, 440 + d), 40, size, 1)
        paint(img, m, [v * (1.25 - d / 45) for v in side], texture=brush)
    paint(img, face, base, 24, 0.75, 22, 0.35, brush * bands)
    inner = rr((34, 32, 446, 416), 24, size, 1)
    edge = np.clip(inner - rr((38, 36, 442, 412), 21, size, 1), 0, 1)
    paint(img, edge, [v * 0.5 for v in base])
    paint(img, np.roll(edge, 3, 0) * (1 - edge), [min(v * 1.3, 255) for v in base])
    for i, (cx, cy) in enumerate(((62, 60), (418, 60), (62, 388), (418, 388))):
        screw(img, cx, cy, 15, turn + i * 37, 1)
    save(img, name)

block('metal_steel', (176, 182, 190), 10)
block('metal_brass', (204, 164, 88), 55)
block('metal_copper', (196, 122, 84), 30)
