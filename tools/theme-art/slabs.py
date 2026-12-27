# Metal blocks that can be cut to any size: the Home block's recipe with light that only runs top to bottom,
# so stretching the middle never bends it. slab_* carry screws; key_* are the small plain ones.
import sys, numpy as np
from PIL import Image, ImageDraw
from scipy.ndimage import distance_transform_edt as edt, gaussian_filter as blur, zoom

OUT, N = sys.argv[1], 480
rng = np.random.default_rng(23)
L = np.array([-0.45, -0.65, 0.61]); L /= np.linalg.norm(L)
HALF = L + [0, 0, 1]; HALF /= np.linalg.norm(HALF)

def shape(draw):
    m = Image.new('L', (N * 2, N * 2)); draw(ImageDraw.Draw(m))
    return np.array(m.resize((N, N), Image.LANCZOS), float) / 255

def rr(box, r): return shape(lambda d: d.rounded_rectangle([v * 2 for v in box], r * 2, fill=255))
def disc(cx, cy, r): return shape(lambda d: d.ellipse([(cx - r) * 2, (cy - r) * 2, (cx + r) * 2, (cy + r) * 2], fill=255))

def paint(img, mask, colour, bevel=0.0, gloss=0.0, sharp=30, ambient=0.45, texture=None, sink=False):
    c = np.ones(mask.shape + (3,)) * np.array(colour, float)
    if texture is not None: c = c * texture[..., None]
    if bevel:
        t = np.clip(edt(mask > 0.5) / bevel, 0, 1)
        z = blur(np.sqrt(1 - (1 - t) ** 2) * bevel, 1.0)
        gy, gx = np.gradient(-z if sink else z)
        n = np.dstack([-gx, -gy, np.ones_like(z)]); n /= np.linalg.norm(n, axis=2, keepdims=True)
        d, sp = np.clip(n @ L, 0, 1), np.clip(n @ HALF, 0, 1) ** sharp * gloss
        c = c * (ambient + (1 - ambient) * d / L[2])[..., None] + 255 * sp[..., None]
    a = mask[..., None]
    img[..., :3] = img[..., :3] * (1 - a) + np.clip(c, 0, 255) * a
    img[..., 3] = np.maximum(img[..., 3], mask * 255)

def screw(img, cx, cy, r, turn):
    paint(img, disc(cx, cy, r * 1.35), (14, 14, 15), r * 0.35, sink=True)
    paint(img, disc(cx, cy, r), (184, 186, 190), r * 0.55, 0.7, 18, 0.4)
    for a in (turn, turn + 90):
        u, v = np.cos(np.radians(a)) * r * 0.64, np.sin(np.radians(a)) * r * 0.64
        arm = shape(lambda d: d.line([((cx - u) * 2, (cy - v) * 2), ((cx + u) * 2, (cy + v) * 2)], fill=255, width=int(r * 0.52)))
        paint(img, arm, (46, 46, 50), 3, 0.3, 12, 0.5, sink=True)

def block(name, base, turn, screws):
    img = np.zeros((N, N, 4))
    face = rr((10, 8, 470, 440), 44)
    y = np.mgrid[0:N, 0:N][0]
    lines = zoom(rng.standard_normal((N, 24)), (1, 20), order=1)[:, :N]
    brush = 1 + blur(lines, (0.5, 3)) * 0.11 + blur(rng.standard_normal((N, N)), (0.4, 9)) * 0.14
    t = y / 440
    # a bright sky across the top, a dim waist, and the floor's light coming back near the foot
    bands = 0.83 + 0.35 * np.exp(-((t - 0.17) / 0.15) ** 2) - 0.07 * np.exp(-((t - 0.52) / 0.09) ** 2) \
        + 0.30 * np.exp(-((t - 0.76) / 0.09) ** 2)
    side = [v * 0.42 for v in base]
    for d in range(30, 0, -1):
        paint(img, rr((10, 8 + d, 470, 440 + d), 44), [v * (1.25 - d / 45) for v in side], texture=brush)
    paint(img, face, base, 26, 0.8, 22, 0.35, brush * bands)
    edge = np.clip(rr((34, 32, 446, 416), 26) - rr((39, 37, 441, 411), 22), 0, 1)
    paint(img, edge, [v * 0.5 for v in base])
    paint(img, np.roll(edge, 3, 0) * (1 - edge), [min(v * 1.32, 255) for v in base])
    if screws:
        for i, (cx, cy) in enumerate(((63, 61), (417, 61), (63, 387), (417, 387))):
            screw(img, cx, cy, 14, turn + i * 37)
    out = Image.fromarray(np.clip(img, 0, 255).astype(np.uint8), 'RGBA').resize((240, 240), Image.LANCZOS)
    out.save(f'{OUT}/{name}.webp', quality=90, method=6)

for metal, base, turn in (('steel', (180, 186, 194), 10), ('brass', (208, 168, 90), 55), ('copper', (206, 126, 82), 30)):
    block('slab_' + metal, base, turn, True)
    block('key_' + metal, base, turn, False)
