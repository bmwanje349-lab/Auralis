# The Cassette theme's cover for a song with no picture: a wound tape reel on its deck.
# Four layers, so the app can turn the tape and hub while the plate and the light stay still.
import sys, numpy as np
from PIL import Image, ImageDraw
from scipy.ndimage import distance_transform_edt as edt, gaussian_filter as blur, zoom

OUT = sys.argv[1]
N = 800
U = N / 1000.0                       # everything below is laid out on a 1000 x 1000 square
CX, CY = 465.0, 545.0                # the spindle
PACK, FLANGE_HUB, HOLE = 372.0, 158.0, 92.0
rng = np.random.default_rng(23)
L = np.array([-0.45, -0.65, 0.61]); L /= np.linalg.norm(L)
HALF = L + [0, 0, 1]; HALF /= np.linalg.norm(HALF)
yy, xx = np.mgrid[0:N, 0:N].astype(float)
radius = np.hypot(xx - CX * U, yy - CY * U) / U
angle = np.arctan2(yy - CY * U, xx - CX * U)

def shape(draw):
    m = Image.new('L', (N * 2, N * 2))
    draw(ImageDraw.Draw(m), 2 * U)
    return np.array(m.resize((N, N), Image.LANCZOS), float) / 255

def disc(cx, cy, r):
    return shape(lambda d, a: d.ellipse([(cx - r) * a, (cy - r) * a, (cx + r) * a, (cy + r) * a], fill=255))

def height(mask, bevel):
    t = np.clip(edt(mask > 0.5) / bevel, 0, 1)
    return blur(np.sqrt(1 - (1 - t) ** 2) * bevel, 1.0)

def paint(img, mask, colour, bevel=0.0, gloss=0.0, sharp=30, ambient=0.45, texture=None, sink=False):
    c = np.ones((N, N, 3)) * np.array(colour, float)
    if texture is not None: c = c * texture[..., None]
    if bevel:
        z = height(mask, bevel * U)
        if sink: z = -z
        gy, gx = np.gradient(z)
        n = np.dstack([-gx, -gy, np.ones_like(z)]); n /= np.linalg.norm(n, axis=2, keepdims=True)
        c = c * (ambient + (1 - ambient) * np.clip(n @ L, 0, 1) / L[2])[..., None]
        c = c + 255 * gloss * (np.clip(n @ HALF, 0, 1) ** sharp)[..., None]
    a = mask[..., None]
    img[..., :3] = img[..., :3] * (1 - a) + np.clip(c, 0, 255) * a
    img[..., 3] = np.maximum(img[..., 3], mask * 255)

def shade(img, mask, amount, soft, dx=0, dy=0):
    s = np.roll(np.roll(blur(mask, soft * U), int(dy * U), 0), int(dx * U), 1) * amount
    img[..., :3] *= (1 - s)[..., None]

def noise(amount, scale=1.0):
    return 1 + blur(rng.standard_normal((N, N)), scale) * amount

def screw(img, cx, cy, r, turn):
    paint(img, disc(cx, cy, r * 1.4), (30, 30, 32), r * 0.4, sink=True)
    head = disc(cx, cy, r)
    a = np.arctan2(yy - cy * U, xx - cx * U)
    paint(img, head, (186, 189, 194), r * 0.6, 0.7, 18, 0.4, 1 + 0.2 * np.cos(2 * (a - 2.2)))
    for t in (turn, turn + 90):
        u, v = np.cos(np.radians(t)) * r * 0.62, np.sin(np.radians(t)) * r * 0.62
        arm = shape(lambda d, k: d.line([((cx - u) * k, (cy - v) * k), ((cx + u) * k, (cy + v) * k)], fill=255, width=int(r * 0.28 * k)))
        paint(img, arm * head, (44, 44, 48), 3, 0.3, 12, 0.5, sink=True)

def save(img, name, q=90):
    Image.fromarray(np.clip(img, 0, 255).astype(np.uint8), 'RGBA').save(f'{OUT}/{name}.webp', quality=q, method=6)

# ---- the deck: brushed plate, the well the reel sits in, its shadow, four screws ----
img = np.zeros((N, N, 4)); img[..., 3] = 255
lines = zoom(rng.standard_normal((N, 40)), (1, 20), order=1)[:, :N]
brush = 1 + blur(lines, (0.5, 3)) * 0.12 + blur(rng.standard_normal((N, N)), (0.4, 8)) * 0.13
t = (xx + yy) / (2 * N)
light = 0.86 + 0.34 * np.exp(-((t - 0.2) / 0.17) ** 2) + 0.16 * np.exp(-((t - 0.78) / 0.12) ** 2) - 0.18 * t
img[..., :3] = np.clip((np.array((150, 153, 160)) * (brush * light)[..., None]), 0, 255)
well = disc(CX, CY, PACK + 34)
paint(img, well, (62, 63, 68), 20, 0.25, 30, 0.45, brush, sink=True)
shade(img, disc(CX, CY, PACK), 0.6, 20, 14, 24)
for cx, cy, turn in ((62, 62, 20), (958, 958, 65), (62, 938, 40)):
    screw(img, cx, cy, 20, turn)
save(img, 'reel_deck', 88)

# ---- the wound tape: oxide brown, layer upon layer ----
img = np.zeros((N, N, 4))
pack = disc(CX, CY, PACK)
# Each turn of the tape catches the light a little differently.
ring = np.interp(radius, np.arange(0, 800, 2.6), rng.standard_normal(len(np.arange(0, 800, 2.6))))
band = np.interp(radius, np.arange(0, 800, 26.0), rng.standard_normal(len(np.arange(0, 800, 26.0))))
tone = 1 + ring * 0.16 + band * 0.07 + 0.05 * np.sin(angle * 2 + 0.6) * np.clip(radius / PACK, 0, 1)
paint(img, pack, (84, 50, 32), 6, 0.12, 20, 0.6, tone * noise(0.04, 0.6))
# the outermost wrap stands a hair proud, with the loose end taped down
rim = np.clip(pack - disc(CX, CY, PACK - 7), 0, 1)
paint(img, rim, (128, 82, 52), 3, 0.3, 24, 0.5)
end = shape(lambda d, a: d.arc([(CX - PACK) * a, (CY - PACK) * a, (CX + PACK) * a, (CY + PACK) * a], 24, 33, fill=255, width=int(12 * a)))
paint(img, end * pack, (214, 178, 120), 3, 0.2, 20, 0.6)
save(img, 'reel_tape')

# ---- the hub: moulded ivory plastic with the six teeth the capstan drives ----
img = np.zeros((N, N, 4))
body = disc(CX, CY, FLANGE_HUB)
shade(img, body, 0, 1)
paint(img, disc(CX, CY, FLANGE_HUB + 9), (26, 17, 12), 5, sink=True)
paint(img, body, (233, 227, 212), 20, 0.35, 26, 0.55, noise(0.03, 0.8))
paint(img, np.clip(disc(CX, CY, 132) - disc(CX, CY, 122), 0, 1), (196, 189, 173), 4, 0.2, 20, 0.6, sink=True)
hole = disc(CX, CY, HOLE)
paint(img, hole, (20, 17, 16), 14, 0.15, 20, 0.5, sink=True)
for i in range(6):
    a = np.radians(i * 60 + 8)
    u, v = np.cos(a), np.sin(a)
    def tooth(d, k, u=u, v=v):
        pts = [(CX + u * r - v * w, CY + v * r + u * w) for r, w in ((HOLE + 3, 17), (HOLE - 34, 11), (HOLE - 34, -11), (HOLE + 3, -17))]
        d.polygon([(x * k, y * k) for x, y in pts], fill=255)
    paint(img, shape(tooth), (228, 222, 206), 8, 0.35, 24, 0.55)
# the slot the tape's end is clipped into, and two moulding marks, so the turning shows
slot = shape(lambda d, a: d.rounded_rectangle([(CX - 12) * a, (CY - 152) * a, (CX + 12) * a, (CY - 102) * a], 6 * a, fill=255))
paint(img, slot, (70, 44, 30), 6, 0.2, 20, 0.6, sink=True)
for deg in (150, 30):
    a = np.radians(deg)
    paint(img, disc(CX + 112 * np.cos(a), CY + 112 * np.sin(a), 8), (130, 122, 108), 6, 0.3, 20, 0.5, sink=True)
save(img, 'reel_hub')

# ---- the light on the glossy tape: it stays put while the reel turns ----
img = np.zeros((N, N, 4))
face = pack * (1 - disc(CX, CY, FLANGE_HUB + 9))
def wedge(at, spread):
    d = np.angle(np.exp(1j * (angle - np.radians(at))))
    return np.exp(-(d / np.radians(spread)) ** 2)
glow = wedge(-128, 15) * 0.42 + wedge(52, 17) * 0.30 + wedge(-118, 4) * 0.20 + wedge(61, 4) * 0.14
fine = 1 + 0.8 * np.interp(radius, np.arange(0, 800, 3.0), rng.standard_normal(len(np.arange(0, 800, 3.0))))
img[..., :3] = (255, 221, 188)
img[..., 3] = np.clip(glow * fine * face * 255, 0, 255)
save(img, 'reel_light')
