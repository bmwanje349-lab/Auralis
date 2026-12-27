"""Pictures for the Departures theme: the airliner, its wheels and lit windows, clouds, land, town and moon.
Everything is built and lit here, so the app only has to move pictures. Writes flight_*.webp in the current folder."""
import numpy as np
from PIL import Image, ImageDraw, ImageFont
from scipy.ndimage import gaussian_filter, zoom

rng = np.random.default_rng(21)

def save(rgba, name, q=88):
    Image.fromarray((np.clip(rgba, 0, 1) * 255 + 0.5).astype(np.uint8)).save(name + '.webp', quality=q, method=6)

def norm(v):
    return v / (np.linalg.norm(v, axis=-1, keepdims=True) + 1e-9)

def smooth(a, b, x):
    t = np.clip((x - a) / (b - a), 0, 1)
    return t * t * (3 - 2 * t)

# ---------------------------------------------------------------- the airliner (x nose-ward, y up, z to viewer)
WHITE, BLUE, GOLD, GREY, DARK, LIP, TYRE, METAL = range(8)
tris = []   # (3x3 points, 3x3 normals, material, part)

def grid_mesh(P, mat, part, flip=False, wrap=True):
    """P is (rings, around, 3); makes smooth triangles."""
    n, m, _ = P.shape
    du = np.gradient(P, axis=0)
    if wrap:
        dv = np.roll(P, -1, axis=1) - np.roll(P, 1, axis=1)
    else:
        dv = np.gradient(P, axis=1)
    N = norm(np.cross(du, dv))
    # point normals away from the middle of each ring
    mid = P.mean(axis=1, keepdims=True)
    out = np.sum(N * (P - mid), axis=-1)
    if np.median(out) < 0: N = -N
    if flip: N = -N
    for i in range(n - 1):
        for j in range(m if wrap else m - 1):
            k = (j + 1) % m
            a, b, c, d = (i, j), (i + 1, j), (i + 1, k), (i, k)
            for t in ((a, b, c), (a, c, d)):
                tris.append((np.array([P[q] for q in t]), np.array([N[q] for q in t]), mat, part))

def fuselage_radius(x):
    r = np.full_like(x, 2.05)
    nose = x > 13
    r[nose] = 2.05 * np.clip(1 - ((x[nose] - 13) / 7.0) ** 2.1, 0, 1) ** 0.62
    tail = x < -8
    r[tail] = 2.05 - 1.75 * ((-8 - x[tail]) / 12.0) ** 1.35
    return r

def fuselage_lift(x):
    y = np.zeros_like(x)
    y[x < -8] = 1.35 * ((-8 - x[x < -8]) / 12.0) ** 1.5
    y[x > 15] = -0.35 * ((x[x > 15] - 15) / 5.0) ** 2
    return y

def body():
    x = np.concatenate([np.linspace(-20, -8, 30), np.linspace(-7.5, 13, 30), np.linspace(13.2, 19.99, 30)])
    r, lift = fuselage_radius(x), fuselage_lift(x)
    a = np.linspace(0, 2 * np.pi, 72, endpoint=False)
    P = np.stack([np.repeat(x[:, None], len(a), 1), lift[:, None] + r[:, None] * np.cos(a), r[:, None] * np.sin(a)], -1)
    grid_mesh(P, WHITE, 'body')

def foil(root, tip, chord0, chord1, thick, mat, part, span_axis):
    """A tapered, rounded aerofoil from root to tip (leading-edge points)."""
    s = np.linspace(0, 1, 18)
    a = np.linspace(0, 2 * np.pi, 36, endpoint=False)
    rows = []
    for f in s:
        le = root + (tip - root) * f
        c = chord0 + (chord1 - chord0) * f
        u = (1 - np.cos(a)) / 2                          # 0 at the leading edge, 1 at the trailing edge
        t = thick * (1 - 0.55 * f) * c * np.sin(a) * (1 - u * 0.65)
        ring = np.repeat(le[None, :], len(a), 0)
        ring[:, 0] -= u * c
        ring[:, span_axis] += t
        rows.append(ring)
    grid_mesh(np.array(rows), mat, part)

def revolve(xs, rs, cy, cz, mat, part, n=40):
    a = np.linspace(0, 2 * np.pi, n, endpoint=False)
    xs, rs = np.array(xs, float), np.array(rs, float)
    P = np.stack([np.repeat(xs[:, None], n, 1), cy + rs[:, None] * np.cos(a), cz + rs[:, None] * np.sin(a)], -1)
    grid_mesh(P, mat, part)

def disc(x, cy, cz, r, mat, part, face=1, n=40):
    a = np.linspace(0, 2 * np.pi, n, endpoint=False)
    ring = np.stack([np.full(n, x), cy + r * np.cos(a), cz + r * np.sin(a)], -1)
    nr = np.array([[face, 0, 0]] * 3, float)
    for i in range(n):
        tris.append((np.array([[x, cy, cz], ring[i], ring[(i + 1) % n]]), nr, mat, part))

def engine(z):
    cy, cx = -2.55, 3.2
    xs = [cx - 2.4, cx - 1.2, cx + 0.2, cx + 1.5, cx + 2.15, cx + 2.35]
    revolve(xs, [0.72, 1.02, 1.2, 1.18, 1.1, 0.99], cy, z, BLUE, 'engine')
    revolve([cx + 2.35, cx + 2.2], [0.99, 0.86], cy, z, LIP, 'engine')
    revolve([cx + 2.2, cx + 1.5], [0.86, 0.8], cy, z, DARK, 'engine')
    disc(cx + 1.5, cy, z, 0.8, DARK, 'engine')
    revolve([cx + 1.5, cx + 2.05], [0.3, 0.02], cy, z, METAL, 'engine')
    revolve([cx - 3.4, cx - 2.3], [0.2, 0.6], cy, z, METAL, 'engine')
    foil(np.array([cx + 0.4, cy + 0.9, z]), np.array([cx - 0.2, -0.9, z]), 2.6, 2.4, 0.09, GREY, 'engine', 2)

def wheel(x, y, z, r, w):
    a = np.linspace(0, 2 * np.pi, 32, endpoint=False)
    rows = []
    for dz, rr in ((-w, r * 0.55), (-w, r * 0.9), (-w * 0.6, r), (w * 0.6, r), (w, r * 0.9), (w, r * 0.55)):
        rows.append(np.stack([x + rr * np.cos(a), y + rr * np.sin(a), np.full_like(a, z + dz)], -1))
    grid_mesh(np.array(rows), TYRE, 'gear')
    for side in (-1, 1):
        ring = np.stack([x + r * 0.55 * np.cos(a), y + r * 0.55 * np.sin(a), np.full_like(a, z + side * w)], -1)
        for i in range(len(a)):
            tris.append((np.array([[x, y, z + side * w * 1.1], ring[i], ring[(i + 1) % len(a)]]),
                         np.array([[0, 0, side]] * 3, float), METAL, 'gear'))

def strut(p0, p1, r):
    p0, p1 = np.array(p0, float), np.array(p1, float)
    d = norm(p1 - p0)
    u = norm(np.cross(d, [0.3, 0.1, 1.0])); v = np.cross(d, u)
    a = np.linspace(0, 2 * np.pi, 12, endpoint=False)
    P = np.array([p0 + (p1 - p0) * f + r * (np.cos(a)[:, None] * u + np.sin(a)[:, None] * v) for f in (0, 0.5, 1)])
    grid_mesh(P, METAL, 'gear')

def airliner():
    body()
    for s in (1, -1):
        root = np.array([6.0, -0.95, 1.5 * s]); tip = np.array([-5.2, 0.55, 17.5 * s])
        foil(root, tip, 7.6, 1.7, 0.075, GREY, 'wing', 1)
        foil(tip.copy(), tip + np.array([-1.6, 2.5, 0.7 * s]), 1.7, 0.6, 0.07, GOLD, 'wing', 2)
        foil(np.array([-14.6, 0.55, 0.9 * s]), np.array([-19.6, 1.15, 7.4 * s]), 3.9, 1.3, 0.07, GREY, 'tail', 1)
        engine(6.3 * s)
        for i in range(3):   # flap track fairings
            z = (4.2 + i * 3.6) * s
            f = (abs(z) - 1.5) / 16
            x = 6.0 - 11.2 * f - (7.6 - 5.9 * f) * 0.86
            revolve([x - 1.3, x - 0.3, x + 1.0, x + 1.5], [0.03, 0.22, 0.2, 0.02], -0.95 + 1.5 * f - 0.25, z, GREY, 'wing', 14)
    foil(np.array([-11.2, 1.7, 0.0]), np.array([-18.3, 8.6, 0.0]), 6.6, 2.3, 0.06, BLUE, 'fin', 2)
    for x, z in ((14.2, 0.0), (-1.2, 2.7), (-1.2, -2.7)):
        top = -1.4 if x > 0 else -1.0
        strut((x, top, z * 0.9), (x, -4.25, z), 0.17)
        strut((x - 1.3, top, z * 0.7), (x, -3.3, z), 0.09)
        for dz in (-0.42, 0.42):
            if x > 0: wheel(x, -4.35, z + dz * 0.8, 0.55, 0.2)
            else:
                wheel(x + 0.8, -4.2, z + dz, 0.72, 0.27); wheel(x - 0.8, -4.2, z + dz, 0.72, 0.27)
        if x < 0: strut((x - 0.8, -4.2, z), (x + 0.8, -4.2, z), 0.14)

# ---------------------------------------------------------------- camera and rasteriser
W, H, SS = 1240, 620, 3
YAW, PITCH, DIST = np.radians(24), np.radians(5), 150.0
cy_, sy_, cp_, sp_ = np.cos(YAW), np.sin(YAW), np.cos(PITCH), np.sin(PITCH)
# turn the nose a little towards the viewer, then look slightly down
ROT = np.array([[1, 0, 0], [0, cp_, -sp_], [0, sp_, cp_]]) @ np.array([[cy_, 0, -sy_], [0, 1, 0], [sy_, 0, cy_]])
SUN = norm(np.array([0.45, 0.72, 0.53]))

def raster(V, w, h, attrs):
    """V: (n,3,3) screen x, y, depth (larger is nearer). attrs: (n,3,k). Returns depth, triangle id, attributes."""
    zb = np.full((h, w), -1e18); ids = np.full((h, w), -1, np.int32)
    out = np.zeros((h, w, attrs.shape[2]), np.float32)
    for t in range(len(V)):
        p = V[t]
        x0, y0 = np.floor(p[:, :2].min(0)).astype(int); x1, y1 = np.ceil(p[:, :2].max(0)).astype(int)
        x0, y0 = max(x0, 0), max(y0, 0); x1, y1 = min(x1, w - 1), min(y1, h - 1)
        if x1 < x0 or y1 < y0: continue
        (ax, ay), (bx, by), (cx, cyy) = p[:, :2]
        area = (bx - ax) * (cyy - ay) - (cx - ax) * (by - ay)
        if abs(area) < 1e-9: continue
        gx, gy = np.meshgrid(np.arange(x0, x1 + 1) + 0.5, np.arange(y0, y1 + 1) + 0.5)
        l0 = ((bx - gx) * (cyy - gy) - (cx - gx) * (by - gy)) / area
        l1 = ((cx - gx) * (ay - gy) - (ax - gx) * (cyy - gy)) / area
        l2 = 1 - l0 - l1
        inside = (l0 >= -1e-6) & (l1 >= -1e-6) & (l2 >= -1e-6)
        if not inside.any(): continue
        z = l0 * p[0, 2] + l1 * p[1, 2] + l2 * p[2, 2]
        sl = (slice(y0, y1 + 1), slice(x0, x1 + 1))
        win = inside & (z > zb[sl])
        if not win.any(): continue
        zb[sl][win] = z[win]; ids[sl][win] = t
        L = np.stack([l0[win], l1[win], l2[win]], -1)
        out[sl][win] = L @ attrs[t]
    return zb, ids, out

def lettering():
    im = Image.new('L', (900, 220), 0)
    d = ImageDraw.Draw(im)
    font = ImageFont.load_default(size=190)
    d.text((450, 110), 'MBS', fill=255, font=font, anchor='mm', stroke_width=4, stroke_fill=255)
    return np.asarray(im, np.float32) / 255

def paint_body(P, albedo, gloss, lit):
    x, y, z = P[:, 0], P[:, 1] - fuselage_lift(P[:, 0].copy()), P[:, 2]
    belly = smooth(-0.95, -1.15, y)
    albedo[:] = albedo * (1 - belly[:, None]) + np.array([0.55, 0.60, 0.68]) * belly[:, None]
    # a long swoosh in deep blue with a gold edge that sweeps up into the tail
    line = -0.75 + np.clip((-4 - x) / 9, 0, 3) ** 2 * 1.5
    albedo[(y < line) & (y > -1.45) & (x < 15)] = (0.05, 0.12, 0.34)
    albedo[x < -13.5 - (y - 0.5) * 1.2] = (0.05, 0.12, 0.34)
    albedo[(y >= line) & (y < line + 0.17) & (x < 15) & (x > -14)] = (0.93, 0.66, 0.18)
    # passenger windows
    cell = 0.78
    u = (x + 10.0) % cell - cell / 2
    win = ((np.abs(u) / 0.17) ** 4 + (np.abs(y - 0.45) / 0.27) ** 4 < 1) & (x > -10) & (x < 12.6)
    frame = ((np.abs(u) / 0.22) ** 4 + (np.abs(y - 0.45) / 0.33) ** 4 < 1) & (x > -10.1) & (x < 12.7) & ~win
    albedo[frame] = (0.66, 0.69, 0.74); albedo[win] = (0.05, 0.08, 0.13); gloss[win] = 1.0
    pane = np.floor((x + 10.0) / cell).astype(int)
    lit[win] = np.where((pane[win] * 7919 % 11) > 1, 1.0, 0.12)
    for dx in (13.2, -10.9, 1.0):   # doors
        edge = (np.abs(np.abs(x - dx) - 0.5) < 0.035) & (y > -0.75) & (y < 1.05)
        edge |= (np.abs(x - dx) < 0.5) & ((np.abs(y - 1.05) < 0.035) | (np.abs(y + 0.75) < 0.035))
        albedo[edge] *= 0.6
    # flight deck glass, wrapped round the nose
    deck = (x > 15.45) & (x < 17.35) & (y > 0.42 - (x - 15.45) * 0.10) & (y < 1.34 - (x - 15.45) * 0.20)
    post = (np.abs(x - 16.35) < 0.05) | (np.abs(np.abs(z) - 0.05) < 0.05)
    albedo[deck] = (0.04, 0.07, 0.12); gloss[deck] = 1.0; lit[deck] = 0.25
    albedo[deck & post] = (0.6, 0.63, 0.68)
    # the name along the upper body
    text = lettering()
    tu = ((x - 2.6) / 9.4 * 899).astype(int); tv = ((1.86 - y) / 1.02 * 219).astype(int)
    on = (tu >= 0) & (tu < 900) & (tv >= 0) & (tv < 220) & (z > 0)
    a = np.zeros(len(x)); a[on] = text[tv[on], tu[on]]
    albedo[:] = albedo * (1 - a[:, None]) + np.array([0.05, 0.12, 0.34]) * a[:, None]

def render_plane():
    airliner()
    P = np.array([t[0] for t in tris]); N = np.array([t[1] for t in tris])
    mats = np.array([t[2] for t in tris]); parts = np.array([t[3] for t in tris])
    V = P @ ROT.T; NV = N @ ROT.T
    persp = DIST / (DIST - V[:, :, 2])
    sx = V[:, :, 0] * persp; sy = V[:, :, 1] * persp
    scale = min((W - 24) / (sx.max() - sx.min()), (H - 24) / (sy.max() - sy.min())) * SS
    ox = W * SS / 2 - (sx.max() + sx.min()) / 2 * scale; oy = H * SS / 2 + (sy.max() + sy.min()) / 2 * scale
    screen = np.stack([ox + sx * scale, oy - sy * scale, V[:, :, 2]], -1)
    attrs = np.concatenate([NV, V, P], -1)
    # shadow map seen from the sun
    a = norm(np.cross(SUN, [0, 1, 0])); b = np.cross(SUN, a)
    L = np.stack([V @ a, V @ b, V @ SUN], -1)
    lo = L[..., :2].reshape(-1, 2).min(0); k = 1400 / (L[..., :2].reshape(-1, 2).max(0) - lo).max()
    Ls = L.copy(); Ls[..., :2] = (L[..., :2] - lo) * k + 2
    smap = raster(Ls, 1408, 1408, np.zeros((len(V), 3, 1)))[0]

    def shade(keep):
        idx = np.nonzero(keep)[0]
        zb, ids, out = raster(screen[idx], W * SS, H * SS, attrs[idx])
        m = ids >= 0
        t = idx[ids[m]]
        n = norm(out[m][:, 0:3]); pv = out[m][:, 3:6]; pm = out[m][:, 6:9]
        view = norm(np.array([0, 0, DIST]) - pv)
        n = np.where((np.sum(n * view, -1) < 0)[:, None], -n, n)
        mat = mats[t]; part = parts[t]
        base = np.array([(0.93, 0.94, 0.96), (0.06, 0.14, 0.38), (0.95, 0.68, 0.18), (0.66, 0.70, 0.76),
                         (0.05, 0.06, 0.08), (0.90, 0.92, 0.95), (0.035, 0.035, 0.04), (0.56, 0.58, 0.62)])
        albedo = base[mat].copy()
        gloss = np.where(mat == LIP, 1.0, np.where(mat == TYRE, 0.0, np.where(mat == DARK, 0.1, 0.45)))
        lit = np.zeros(len(t))
        sel = part == 'body'
        al, gl, li = albedo[sel], gloss[sel], lit[sel]
        paint_body(pm[sel], al, gl, li)
        albedo[sel], gloss[sel], lit[sel] = al, gl, li
        fin = (part == 'fin')
        sweep = pm[:, 1] - 1.7 + (pm[:, 0] + 15) * 0.55
        albedo[fin & (np.abs(sweep - 2.6) < 0.55)] = (0.95, 0.68, 0.18)
        albedo[fin & (np.abs(sweep - 3.7) < 0.18)] = (0.93, 0.94, 0.96)
        wing = part == 'wing'
        albedo[wing & (mat == GREY) & (np.abs((np.abs(pm[:, 2]) % 3.6) - 1.8) < 0.025)] *= 0.75
        albedo[(part == 'engine') & (np.abs(pm[:, 0] - 4.9) < 0.11) & (mat == BLUE)] = (0.95, 0.68, 0.18)
        fan = (mat == DARK) & (part == 'engine')
        ang = np.arctan2(pm[:, 2] - np.sign(pm[:, 2]) * 6.3, pm[:, 1] + 2.55)
        albedo[fan] += (np.maximum(0, np.sin(ang * 22)) * 0.14)[fan][:, None]
        # sunlight with soft shadow, sky from above, warm bounce from below
        ls = np.stack([pv @ a, pv @ b], -1); ls = (ls - lo) * k + 2
        depth = pv @ SUN
        vis = np.zeros(len(t))
        for dx in (-2, 0, 2):
            for dy in (-2, 0, 2):
                q = smap[np.clip(ls[:, 1].astype(int) + dy, 0, 1407), np.clip(ls[:, 0].astype(int) + dx, 0, 1407)]
                vis += q < depth + 0.35
        vis /= 9
        ndl = np.clip(np.sum(n * SUN, -1), 0, 1)
        up = n[:, 1]
        sky = np.array([0.40, 0.52, 0.74]); ground = np.array([0.33, 0.28, 0.27])
        amb = ground + (sky - ground) * smooth(-0.7, 0.7, up)[:, None]
        col = albedo * (amb * 0.86 + np.array([1.0, 0.93, 0.82]) * (ndl * vis * 0.78)[:, None])
        refl = 2 * np.sum(n * view, -1)[:, None] * n - view
        env = np.where((refl[:, 1] > 0)[:, None],
                       np.array([0.86, 0.90, 0.98]) - np.array([0.55, 0.42, 0.18]) * np.clip(refl[:, 1], 0, 1)[:, None],
                       np.array([0.45, 0.38, 0.36]) * (1 + refl[:, 1:2] * 0.6))
        fres = 0.04 + 0.96 * (1 - np.clip(np.sum(n * view, -1), 0, 1)) ** 4
        col += (env - col) * (np.clip(fres + gloss ** 3 * 0.45, 0, 1) * np.clip(gloss + 0.2, 0, 1))[:, None]
        half = norm(SUN + view)
        spec = np.clip(np.sum(n * half, -1), 0, 1) ** 90 * gloss * vis
        col += spec[:, None] * np.array([1.0, 0.95, 0.86]) * 0.9
        rgba = np.zeros((H * SS, W * SS, 4), np.float32)
        rgba[m, :3] = np.clip(col, 0, 1); rgba[m, 3] = 1
        glow = np.zeros((H * SS, W * SS), np.float32); glow[m] = lit
        which = np.zeros((H * SS, W * SS), bool); which[m] = part == 'gear'
        return rgba, glow, which

    def down(x):
        h, w = x.shape[0] // SS, x.shape[1] // SS
        return x.reshape(h, SS, w, SS, -1).mean((1, 3))

    def straight(rgba):   # average with alpha so edges do not go grey
        d = down(np.concatenate([rgba[..., :3] * rgba[..., 3:], rgba[..., 3:]], -1))
        d[..., :3] /= np.maximum(d[..., 3:], 1e-4)
        return d

    rgba, glow, _ = shade(parts != 'gear')
    save(straight(rgba), 'flight_plane', 92)
    g = down(glow[..., None])[..., 0]
    g = np.clip(g + gaussian_filter(g, 3) * 1.6, 0, 1)
    save(np.dstack([np.ones_like(g), np.full_like(g, 0.83), np.full_like(g, 0.50), g]), 'flight_windows', 90)
    full, _, which = shade(np.ones(len(tris), bool))
    full[~which] = 0
    save(straight(full), 'flight_gear', 90)
    # where the lights and engines sit, as fractions of the picture, for the app
    for name, p in (('nose', (19.9, -0.3, 0)), ('tail', (-20, 1.4, 0)), ('wing_near', (-6.6, 3.0, 18.2)),
                    ('wing_far', (-6.6, 3.0, -18.2)), ('beacon', (0, 2.1, 0)), ('eng_near', (-0.2, -2.55, 6.3)),
                    ('eng_far', (-0.2, -2.55, -6.3)), ('wheel', (-1.2, -4.92, 2.7)), ('nose_wheel', (14.2, -4.9, 0))):
        v = ROT @ np.array(p, float); f = DIST / (DIST - v[2])
        print(name, round((ox + v[0] * f * scale) / (W * SS), 4), round((oy - v[1] * f * scale) / (H * SS), 4))

# ---------------------------------------------------------------- clouds: real volumes, lit from above
def noise3(shape, cells, seed, wrap_x=False):
    r = np.random.default_rng(seed)
    g = r.random(tuple(c + 1 for c in cells)).astype(np.float32)
    if wrap_x: g[:, :, -1] = g[:, :, 0]
    return zoom(g, [s / (c + 1) for s, c in zip(shape, cells)], order=3 if min(cells) > 2 else 1, mode='nearest')[:shape[0], :shape[1], :shape[2]]

def fbm3(shape, base, seed, wrap_x=False):
    out = 0; amp = 1; tot = 0
    for o in range(4):
        cells = tuple(min(b * 2 ** o, s - 1) for b, s in zip(base, shape))
        out = out + amp * noise3(shape, cells, seed + o, wrap_x); tot += amp; amp *= 0.55
    return out / tot

def light_and_render(d, dens, sigma):
    """d is (depth, height, width) density, near slice first. Returns grey light and alpha."""
    shadow = np.zeros_like(d)
    run = np.zeros((d.shape[0], d.shape[2]), np.float32)
    for y in range(d.shape[1]):           # sun from the upper right and a little in front
        shadow[:, y, :] = run
        run = np.roll(run, -1, axis=1) * 0.985 + d[:, y, :] * dens
    T = np.ones(d.shape[1:], np.float32); C = np.zeros(d.shape[1:], np.float32)
    for z in range(d.shape[0]):
        a = 1 - np.exp(-d[z] * sigma)
        lum = 0.20 + 0.66 * np.exp(-shadow[z] * 0.9) + 0.22 * np.exp(-shadow[z] * 0.18)
        C += T * a * lum; T *= 1 - a
    alpha = 1 - T
    return np.clip(C / np.maximum(alpha, 1e-4), 0, 1), alpha

def cumulus(seed, name):
    D, Hh, Ww = 80, 300, 560
    r = np.random.default_rng(seed)
    z, y, x = np.mgrid[0:D, 0:Hh, 0:Ww].astype(np.float32)
    shape = np.zeros((D, Hh, Ww), np.float32)
    for _ in range(26):
        cx = r.normal(Ww * 0.5, Ww * 0.16); rad = r.uniform(34, 80) * np.exp(-((cx - Ww * 0.5) / (Ww * 0.3)) ** 2)
        if rad < 18: continue
        cyy = Hh * 0.74 - rad * r.uniform(0.2, 0.95); cz = r.uniform(24, 56)
        dist = np.sqrt((x - cx) ** 2 + (y - cyy) ** 2 + ((z - cz) * 2.2) ** 2)
        shape = np.maximum(shape, np.clip(1 - dist / rad, 0, 1))
    shape *= smooth(Hh * 0.82, Hh * 0.68, y)
    n = fbm3((D, Hh, Ww), (5, 9, 16), seed * 10)
    d = smooth(0.02, 0.22, shape + (n - 0.56) * 1.25 * smooth(0.0, 0.08, shape))
    lum, a = light_and_render(d, 0.085, 0.16)
    save(np.dstack([lum, lum, lum, a]), name, 86)

def cloud_sea():
    D, Hh, Ww = 72, 280, 768
    z, y, x = np.mgrid[0:D, 0:Hh, 0:Ww].astype(np.float32)
    big = fbm3((D, Hh, Ww), (3, 2, 7), 400, wrap_x=True)
    fine = fbm3((D, Hh, Ww), (8, 14, 36), 410, wrap_x=True)
    top = Hh * 0.56 - (big - 0.5) * 300 + z * 0.55
    d = smooth(-14, 22, y - top + (fine - 0.5) * 120)
    lum, a = light_and_render(d, 0.05, 0.11)
    a = a * smooth(Hh - 1, Hh * 0.66, y[0])          # melts away below, so no edge shows
    save(np.dstack([lum, lum, lum, a]), 'flight_sea', 84)

# ---------------------------------------------------------------- land, town and moon (grey, tinted in the app)
def periodic(x, width, freqs, seed):
    r = np.random.default_rng(seed)
    out = 0
    for f, a in freqs:
        out = out + a * np.sin(2 * np.pi * f * x / width + r.uniform(0, 6.28))
    return out

def land():
    Ww, Hh = 1440, 360
    x = np.arange(Ww); y = np.arange(Hh)[:, None]
    img = np.zeros((Hh, Ww)); a = np.zeros((Hh, Ww))
    grain = zoom(rng.random((61, 241)), (Hh / 61, Ww / 241), order=3)[:Hh, :Ww].clip(0, 1)
    for i, (base, amp, tone) in enumerate(((120, 46, 0.78), (190, 34, 0.55), (262, 22, 0.33))):
        jag = periodic(x, Ww, ((3, 1.0), (7, 0.55), (17, 0.22), (41, 0.09), (97, 0.04)), 50 + i)
        ridge = base - amp * np.abs(jag)
        m = np.clip(y - ridge, 0, 1)
        shade = tone + (grain - 0.5) * 0.10 + 0.16 * smooth(0, 90, y - ridge) * (0.8 - tone)
        if i == 0:   # snow on the far peaks, lit on one side
            slope = np.gradient(ridge)
            snow = smooth(30, 6, y - ridge - (grain - 0.5) * 8) * smooth(120, 70, ridge)
            shade = shade + snow * np.where(slope < 0, 0.2, 0.06)
        img = img * (1 - m) + shade * m; a = np.maximum(a, m)
    im = Image.fromarray((np.clip(img, 0, 1) * 255).astype(np.uint8))
    alpha = Image.fromarray((a * 255).astype(np.uint8))
    d, da = ImageDraw.Draw(im), ImageDraw.Draw(alpha)
    for _ in range(520):   # pine woods along the near hill
        tx = int(rng.uniform(0, Ww)); ty = int(rng.uniform(268, 340)); s = rng.uniform(9, 24) * (ty / 300)
        for ox in (-Ww, 0, Ww):
            pts = [(tx + ox, ty - s), (tx + ox - s * 0.32, ty), (tx + ox + s * 0.32, ty)]
            d.polygon(pts, fill=int(rng.uniform(40, 66))); da.polygon(pts, fill=255)
    g = np.asarray(im) / 255.0
    save(np.dstack([g, g, g, np.asarray(alpha) / 255.0]), 'flight_land', 86)

def town():
    Ww, Hh, S = 1440, 360, 2
    im = Image.new('LA', (Ww * S, Hh * S), (0, 0)); lit = Image.new('RGBA', (Ww * S, Hh * S), (0, 0, 0, 0))
    d, l = ImageDraw.Draw(im), ImageDraw.Draw(lit)
    r = np.random.default_rng(5)
    def box(x0, y0, x1, y1, tone): d.rectangle([x0 * S, y0 * S, x1 * S, y1 * S], fill=(tone, 255))
    def window(x0, y0, w, h, warm=True):
        c = (255, int(r.integers(190, 225)), int(r.integers(110, 160)), 255) if warm else (170, 215, 255, 255)
        l.rectangle([x0 * S, y0 * S, (x0 + w) * S, (y0 + h) * S], fill=c)
    for layer, (tone, lo, hi) in enumerate(((120, 90, 200), (82, 50, 130))):
        x = 0
        while x < Ww - 20:
            w = int(r.integers(24, 62)); w = min(w, Ww - x); top = Hh - int(r.integers(lo, hi)) + layer * 20
            box(x, top, x + w - 3, Hh, tone)
            box(x + 3, top - 5, x + w - 6, top, tone - 14)
            if r.random() < 0.2: box(x + w // 2, top - 34, x + w // 2 + 1, top, tone)
            for wy in range(top + 8, Hh - 8, 11):
                for wx in range(x + 5, x + w - 9, 8):
                    if r.random() < 0.34: window(wx, wy, 3, 5, r.random() < 0.85)
            x += w
    # the airport: a long glass terminal and its control tower
    box(380, 272, 720, Hh, 64); d.pieslice([380 * S, 250 * S, 720 * S, 296 * S], 180, 360, fill=(74, 255))
    for wx in range(392, 708, 14): window(wx, 283, 10, 26, False); window(wx, 318, 10, 14)
    box(792, 150, 808, Hh, 72); box(772, 122, 828, 152, 62); box(778, 112, 822, 122, 80); box(799, 82, 801, 112, 80)
    for wx in range(776, 822, 9): window(wx, 129, 7, 13, False)
    im = im.resize((Ww, Hh), Image.LANCZOS); lit = np.asarray(lit.resize((Ww, Hh), Image.LANCZOS), np.float32) / 255
    g = np.asarray(im, np.float32) / 255
    save(np.dstack([g[..., 0], g[..., 0], g[..., 0], g[..., 1]]), 'flight_town', 86)
    glow = gaussian_filter(lit[..., 3], 2.5)
    a = np.clip(lit[..., 3] + glow * 0.7, 0, 1)
    rgb = lit[..., :3] * lit[..., 3:] + np.array([1.0, 0.75, 0.45]) * (1 - lit[..., 3:])
    save(np.dstack([rgb, a]), 'flight_townlights', 86)

def moon():
    n = 256
    y, x = np.mgrid[0:n, 0:n].astype(np.float32)
    u, v = (x - n / 2) / (n * 0.47), (y - n / 2) / (n * 0.47)
    rr = u * u + v * v
    z = np.sqrt(np.clip(1 - rr, 0, 1))
    seas = zoom(rng.random((9, 9)), n / 9, order=3)[:n, :n]
    g = 0.95 - smooth(0.45, 0.85, seas) * 0.13
    for _ in range(70):
        cx, cyy = rng.uniform(0.1, 0.9, 2) * n; s = rng.uniform(2, 11) * rng.random() + 2
        d = np.sqrt((x - cx) ** 2 + (y - cyy) ** 2) / s
        g += np.exp(-((d - 1) * 3) ** 2) * 0.03 - np.exp(-(d * 1.5) ** 2) * 0.05
    g *= 0.72 + 0.28 * z + 0.06 * (-u)
    a = smooth(1.0, 0.975, np.sqrt(rr))
    save(np.dstack([g, g * 0.985, g * 0.93, a]), 'flight_moon', 90)

if __name__ == '__main__':
    render_plane()
    for i, s in enumerate((3, 11, 29, 47)):
        cumulus(s, f'flight_cloud_{i}')
    cloud_sea()
    land()
    town()
    moon()
