"""Pictures for the Orrery theme: a rocket and the places it flies past, each built and lit here (planets as real
spheres, the black hole by bending light round it). Writes voyage_*.webp in the current folder."""
import numpy as np
from PIL import Image, ImageDraw, ImageFont
from scipy.ndimage import gaussian_filter, zoom, map_coordinates
import flight as F
from flight import norm, smooth

rng = np.random.default_rng(99)

def save(rgba, name, q=86):
    a = (np.clip(rgba, 0, 1) * 255 + 0.5).astype(np.uint8)
    Image.fromarray(a).save('voyage_' + name + '.webp', quality=q, method=4)

# ------------------------------------------------------------------ noise
_L = rng.random((64, 64, 64)).astype(np.float32)

def noise(p):
    i = np.floor(p).astype(np.int64); f = (p - i).astype(np.float32); f = f * f * (3 - 2 * f)
    x, y, z = i[..., 0] & 63, i[..., 1] & 63, i[..., 2] & 63
    X, Y, Z = (x + 1) & 63, (y + 1) & 63, (z + 1) & 63
    fx, fy, fz = f[..., 0], f[..., 1], f[..., 2]
    a = _L[x, y, z] * (1 - fx) + _L[X, y, z] * fx; b = _L[x, Y, z] * (1 - fx) + _L[X, Y, z] * fx
    c = _L[x, y, Z] * (1 - fx) + _L[X, y, Z] * fx; d = _L[x, Y, Z] * (1 - fx) + _L[X, Y, Z] * fx
    return (a * (1 - fy) + b * fy) * (1 - fz) + (c * (1 - fy) + d * fy) * fz

def fbm(p, octaves=5, gain=0.55):
    s, a, t = 0, 1.0, 0
    for o in range(octaves):
        s = s + a * noise(p * 2.03 ** o + o * 11.7); t += a; a *= gain
    return s / t

def flat(w, h, scale, z=0.0):
    y, x = np.mgrid[0:h, 0:w].astype(np.float32)
    return np.stack([x / scale, y / scale, np.full_like(x, z)], -1)

def ramp(t, stops):
    xs = [s[0] for s in stops]
    return np.stack([np.interp(t, xs, [((s[1] >> k) & 255) / 255 for s in stops]) for k in (16, 8, 0)], -1).astype(np.float32)

# ------------------------------------------------------------------ worlds
def sphere(size, radius, tilt=0.0, spin=0.0):
    """Screen grid of a sphere: surface point in its own frame, view normal, coverage."""
    y, x = np.mgrid[0:size, 0:size].astype(np.float32)
    u = (x + 0.5 - size / 2) / radius; v = -(y + 0.5 - size / 2) / radius
    rr = u * u + v * v
    w = np.sqrt(np.clip(1 - rr, 0, 1))
    n = np.stack([u, v, w], -1)
    cover = np.clip((1 - np.sqrt(rr)) * radius + 0.5, 0, 1)
    c, s = np.cos(tilt), np.sin(tilt)
    m = np.array([[c, -s, 0], [s, c, 0], [0, 0, 1]]) @ np.array([[np.cos(spin), 0, np.sin(spin)], [0, 1, 0], [-np.sin(spin), 0, np.cos(spin)]])
    return (n @ m).astype(np.float32), n, cover

def over(size, color, cover, n, sun, air=None, halo=0.0, night=None, radius=1.0, soft=0.12):
    ndl = np.sum(n * norm(np.array(sun, float)), -1)
    lit = smooth(-soft, soft * 2, ndl) * np.clip(ndl + soft, 0, 1) ** 0.8
    rgb = color * (0.025 + 1.08 * lit)[..., None]
    if night is not None:
        rgb += night * smooth(0.08, -0.15, ndl)[..., None]
    alpha = cover.copy()
    if air is not None:
        edge = (1 - n[..., 2]) ** 2.2
        rgb += np.array(air) * (edge * smooth(-0.25, 0.5, ndl))[..., None] * 0.95
        y, x = np.mgrid[0:size, 0:size].astype(np.float32)
        d = np.sqrt((x + 0.5 - size / 2) ** 2 + (y + 0.5 - size / 2) ** 2) / radius
        side = ((x - size / 2) * sun[0] - (y - size / 2) * sun[1]) / (d * radius + 1e-3)
        glow = np.exp(-np.clip(d - 1, 0, None) / halo) * (d >= 1 - 1 / radius) * np.clip(0.55 + side, 0.05, 1)
        out = (1 - cover) * glow * smooth(size / 2 / radius, 1.0, d)
        rgb = (rgb * cover[..., None] + np.array(air) * out[..., None]) / np.maximum(cover + out, 1e-4)[..., None]
        alpha = np.clip(cover + out, 0, 1)
    return np.dstack([rgb, alpha])

def craters(q, count, small, big, seed):
    r = np.random.default_rng(seed)
    h = np.zeros(q.shape[:2], np.float32)
    for _ in range(count):
        c = norm(r.normal(size=3)).astype(np.float32)
        s = small + (big - small) * r.random() ** 4
        d = np.sqrt(np.clip(np.sum((q - c) ** 2, -1), 0, None)) / s
        near = d < 1.6
        dn = d[near]
        h[near] += s * (np.exp(-((dn - 1) * 4) ** 2) * 0.5 - (1 - np.clip(dn, 0, 1) ** 2) * 0.55)
    return h

def relief(n, height, strength):
    gy, gx = np.gradient(height)
    bump = np.stack([-gx, gy, np.zeros_like(gx)], -1) * strength
    return norm(n + bump * n[..., 2:3]).astype(np.float32)

def earth():
    S, R = 1200, 550
    q, n, cover = sphere(S, R, 0.35, 0.6)
    warp = fbm(q * 3.1, 4)
    h = fbm(q * 1.7 + warp[..., None] * 1.3, 7, 0.58)
    land = smooth(0.515, 0.530, h)
    sea = ramp(h, [(0.3, 0x03163A), (0.47, 0x0A3A72), (0.515, 0x1F6E94)])
    dry = fbm(q * 4.0 + 5, 5)
    ground = ramp(dry, [(0.35, 0x1E4A24), (0.5, 0x3F6A2E), (0.58, 0x9A8656), (0.7, 0xC4A676)])
    ground = ground * (0.8 + 0.5 * fbm(q * 14, 4))[..., None]
    color = sea + (ground - sea) * land[..., None]
    ice = smooth(0.82, 0.9, np.abs(q[..., 1]) + (fbm(q * 9, 4) - 0.5) * 0.25)
    color += (np.array([0.9, 0.93, 0.97]) - color) * ice[..., None]
    swirl = fbm(q * 2.2 + fbm(q * 4.5, 4)[..., None] * 2.2, 6, 0.6)
    cloud = smooth(0.50, 0.70, swirl) * (0.55 + 0.45 * fbm(q * 18, 3))
    cloud = np.clip(cloud * 1.35, 0, 0.95)
    color = color * (1 - cloud)[..., None] + np.array([0.97, 0.98, 1.0]) * cloud[..., None]
    town = smooth(0.66, 0.82, fbm(q * 38, 3)) * smooth(0.55, 0.7, fbm(q * 7, 3)) * land * (1 - cloud) * (1 - ice)
    night = np.array([1.0, 0.72, 0.36]) * np.clip(town * 1.8, 0, 1)[..., None]
    save(over(S, color, cover, n, (-0.62, 0.45, 0.62), air=(0.35, 0.62, 1.0), halo=0.022, night=night, radius=R), 'earth', 88)

def moon():
    S, R = 800, 388
    q, n, cover = sphere(S, R, 0.1, 1.9)
    h = craters(q, 650, 0.012, 0.17, 4) * 0.7 + (fbm(q * 9, 5) - 0.5) * 0.04
    seas = smooth(0.47, 0.57, fbm(q * 1.9 + 3, 5))
    color = ramp(fbm(q * 6, 6), [(0.3, 0x6F6E6C), (0.5, 0x99968F), (0.7, 0xC2BEB4)]) * (1 - seas * 0.48)[..., None]
    color = color * (1 + np.clip(h * 4, -0.16, 0.3))[..., None]
    save(over(S, color, cover, relief(n, h, R * 0.34), (0.68, 0.3, 0.55), radius=R, soft=0.05), 'moon', 86)

def mars():
    S, R = 900, 420
    q, n, cover = sphere(S, R, -0.3, 0.2)
    w = fbm(q * 2.5, 4)
    a = fbm(q * 2.0 + w[..., None] * 1.5, 7, 0.6)
    color = ramp(a, [(0.33, 0x4A1F12), (0.46, 0x8E3A1C), (0.55, 0xC1602E), (0.68, 0xE09A62)])
    color *= (0.82 + 0.36 * fbm(q * 16, 4))[..., None]
    # the long canyon
    lat = q[..., 1] + 0.08 + (fbm(q * 5, 4) - 0.5) * 0.16
    rift = np.exp(-(lat / 0.022) ** 2) * smooth(-0.6, -0.1, q[..., 0]) * smooth(0.75, 0.3, q[..., 0])
    color *= (1 - rift * 0.55)[..., None]
    cap = smooth(0.87, 0.91, q[..., 1] + (fbm(q * 12, 4) - 0.5) * 0.1)
    color += (np.array([0.96, 0.92, 0.88]) - color) * cap[..., None]
    h = craters(q, 260, 0.012, 0.13, 8) + (fbm(q * 11, 4) - 0.5) * 0.04 - rift * 0.04
    save(over(S, color, cover, relief(n, h, R * 0.4), (-0.6, 0.35, 0.7), air=(1.0, 0.55, 0.36), halo=0.015, radius=R), 'mars', 86)

def jupiter():
    S, R = 1100, 530
    q, n, cover = sphere(S, R, 0.12, 0.0)
    flow = np.stack([q[..., 0] * 2.0, q[..., 1] * 11, q[..., 2] * 2.0], -1)
    t1 = fbm(flow + fbm(q * 5, 4)[..., None] * 2.0, 6)
    lat = q[..., 1] + (t1 - 0.5) * 0.11
    color = ramp(lat, [(-1, 0x6A5A55), (-0.72, 0x9C8570), (-0.56, 0xD9C7A6), (-0.42, 0xA9693F), (-0.30, 0xEFE3C8),
                       (-0.17, 0xD8B98F), (-0.07, 0xF5EBD6), (0.06, 0xE8D2AE), (0.17, 0x9E5A37), (0.27, 0xC9966A),
                       (0.37, 0xF1E4CB), (0.50, 0xB58560), (0.62, 0xD3BE9E), (0.78, 0x8E7A6C), (1, 0x5F5355)])
    # the great red spot, with the bands bending round it
    c = norm(np.array([0.22, -0.30, 0.93]))
    d = np.sqrt(((q[..., 0] - c[0]) / 0.23) ** 2 + ((q[..., 1] - c[1]) / 0.12) ** 2) + (fbm(q * 14, 4) - 0.5) * 0.35
    ang = np.arctan2((q[..., 1] - c[1]) / 0.12, (q[..., 0] - c[0]) / 0.23)
    spiral = 0.5 + 0.5 * np.sin(ang * 2 + d * 11 + fbm(q * 9, 4) * 5)
    spot = ramp(spiral, [(0, 0x8C2F1C), (0.55, 0xC4553A), (1, 0xE29A70)])
    m = (smooth(1.15, 0.75, d) * (q[..., 2] > 0))[..., None]
    color = color * (1 - m) + spot * m
    ring = (np.exp(-((d - 1.28) / 0.14) ** 2) * (q[..., 2] > 0))[..., None]
    color = color * (1 - ring * 0.7) + np.array([0.96, 0.91, 0.82]) * ring * 0.7
    color *= (0.86 + 0.28 * fbm(flow * 3.2, 4))[..., None]
    color *= (0.55 + 0.45 * n[..., 2] ** 0.45)[..., None]
    save(over(S, color, cover, n, (-0.55, 0.25, 0.8), air=(0.78, 0.74, 0.70), halo=0.008, radius=R, soft=0.2), 'jupiter', 86)

def saturn():
    W, H, SS = 1400, 900, 2
    y, x = np.mgrid[0:H * SS, 0:W * SS].astype(np.float32)
    px = (x / SS - W / 2) / 300; py = -(y / SS - H / 2) / 300       # planet radius 1
    a, roll = np.radians(21), np.radians(-13)
    u = px * np.cos(roll) + py * np.sin(roll); v = -px * np.sin(roll) + py * np.cos(roll)
    # ring plane and sphere, seen straight on; the plane is tipped towards us
    axis = np.array([0, np.cos(a), np.sin(a)])
    sun = norm(np.array([-0.65, 0.42, 0.62]))
    sunl = np.array([sun[0] * np.cos(roll) + sun[1] * np.sin(roll), -sun[0] * np.sin(roll) + sun[1] * np.cos(roll), sun[2]])
    rr = u * u + v * v
    zs = np.sqrt(np.clip(1 - rr, 0, None))
    zr = -v * axis[1] / axis[2]
    P = np.stack([u, v, zr], -1)
    rad = np.linalg.norm(P, axis=-1)
    grain = fbm(np.stack([rad * 38, rad * 0, rad * 0], -1), 5, 0.7)
    dens = np.interp(rad, [1.22, 1.25, 1.5, 1.52, 1.93, 1.95, 2.01, 2.03, 2.25, 2.27], [0, 0.35, 0.5, 0.95, 0.9, 0.08, 0.08, 0.75, 0.62, 0])
    dens = np.clip(dens * (0.45 + 1.15 * grain), 0, 0.97)
    rcol = ramp(rad + (grain - 0.5) * 0.18, [(1.2, 0x6E5E4E), (1.5, 0xB59C7C), (1.72, 0xF0DDB8), (1.93, 0xC9AE88), (2.1, 0xD8C6A8), (2.3, 0x8C7C6A)])
    b = np.sum(P * sunl, -1); inshadow = (b < 0) & (np.sum(P * P, -1) - b * b < 1)
    rlit = rcol * np.where(inshadow, 0.10, 1.0)[..., None] * 1.05
    N = np.stack([u, v, zs], -1)
    lat = N @ axis
    band = lat + (fbm(N * np.array([3, 16, 3]), 5) - 0.5) * 0.07
    body = ramp(band, [(-1, 0x7A6A58), (-0.6, 0xBFA57C), (-0.4, 0xE7CF9E), (-0.22, 0xCFAE7C), (0, 0xF3E0B4), (0.18, 0xD8BC8A),
                       (0.36, 0xEBD6A6), (0.55, 0xB89A74), (0.75, 0xC7B190), (1, 0x6C7080)])
    ndl = np.sum(N * sunl, -1)
    lit = np.clip(ndl + 0.1, 0, 1) ** 0.85
    t = -(N @ axis) / (sunl @ axis)
    hit = np.linalg.norm(N + t[..., None] * sunl, axis=-1)
    cast = (t > 0) * smooth(1.22, 1.3, hit) * smooth(2.27, 2.2, hit)
    body = body * ((0.03 + 1.05 * lit) * (1 - cast * 0.55) * (0.6 + 0.4 * zs ** 0.4))[..., None]
    onball = rr < 1
    front = (zr > zs) | ~onball
    ra = np.where(front, dens, 0)[..., None]
    rgb = np.where(onball[..., None], body, 0) * (1 - ra) + rlit * ra
    alpha = onball * 1.0 + (~onball) * ra[..., 0]
    rgb = np.where(onball[..., None], rgb, rlit)
    d = np.dstack([rgb * alpha[..., None], alpha]).reshape(H, SS, W, SS, 4).mean((1, 3))
    d[..., :3] /= np.maximum(d[..., 3:], 1e-4)
    save(d, 'saturn', 88)

def rocks():
    for k in range(4):
        S, R = 300, 112
        y, x = np.mgrid[0:S, 0:S].astype(np.float32)
        u = (x - S / 2) / R; v = -(y - S / 2) / R
        ang = np.arctan2(v, u)
        lump = fbm(np.stack([np.cos(ang) * 1.6 + k * 9, np.sin(ang) * 1.6, ang * 0], -1), 5, 0.6)
        squash = 0.72 + 0.1 * k
        r = np.sqrt(u * u + (v / squash) ** 2) / (0.62 + lump * 0.8)
        z = np.sqrt(np.clip(1 - r * r, 0, 1))
        q = np.stack([u, v, z], -1)
        h = z * 0.6 + (fbm(q * 3.0 + k * 5, 5, 0.52) - 0.5) * 0.8 + craters(norm(q).astype(np.float32), 60, 0.07, 0.38, 30 + k) * 0.8
        gy, gx = np.gradient(gaussian_filter(h, 1.3))
        n = norm(np.stack([-gx * R * 0.9, gy * R * 0.9, np.ones_like(h)], -1))
        ndl = np.clip(n @ norm(np.array([-0.7, 0.5, 0.45])), 0, 1)
        color = ramp(fbm(q * 5 + k, 5), [(0.3, 0x46392F), (0.5, 0x7C6A58), (0.72, 0xA8957C)])
        rgb = color * (0.06 + 1.25 * ndl * (0.35 + 0.65 * z ** 0.3))[..., None]
        save(np.dstack([rgb, smooth(1.0, 0.95, r)]), f'rock_{k}', 86)

# ------------------------------------------------------------------ deep space
def stars():
    W, H = 720, 1440
    img = np.zeros((H, W, 3), np.float32)
    for count, lo, hi, blur in ((5200, 0.10, 0.45, 0.45), (900, 0.3, 0.8, 0.6), (120, 0.7, 1.0, 0.9)):
        layer = np.zeros((H, W, 3), np.float32)
        xs, ys = rng.integers(0, W, count), rng.integers(0, H, count)
        tone = np.array([[0.72, 0.82, 1.0], [1, 1, 1], [1.0, 0.9, 0.72], [1.0, 0.76, 0.6]])[rng.choice(4, count, p=[0.3, 0.45, 0.17, 0.08])]
        layer[ys, xs] = tone * rng.uniform(lo, hi, count)[:, None]
        layer = gaussian_filter(layer, (blur, blur, 0), mode='wrap') * (2 * np.pi * blur * blur) ** 0.75
        img += layer * 1.5
    y, x = np.mgrid[0:H, 0:W].astype(np.float32)
    # the milky way, wrapping top to bottom so the sky can scroll for ever
    a = 2 * np.pi * y / H
    q = np.stack([x / 110, np.cos(a) * 2.1, np.sin(a) * 2.1], -1)
    band = np.exp(-(((x - W * (0.5 + 0.22 * np.sin(a))) / (W * 0.2)) ** 2))
    milk = smooth(0.38, 0.78, fbm(q * 1.6, 6, 0.62)) * band
    dark = smooth(0.48, 0.66, fbm(q * 3.0 + 7, 6, 0.6))
    img += (milk * (1 - dark * 0.85))[..., None] * np.array([0.20, 0.17, 0.24])
    save(np.dstack([img, np.clip(img.max(-1) * 2.2, 0, 1)]), 'stars', 80)

def nebula():
    W, H = 900, 1600
    p = flat(W, H, 260.0)
    warp = np.stack([fbm(p + 3, 5), fbm(p + 9, 5), fbm(p + 1, 3)], -1) - 0.5
    gas = fbm(p * 0.9 + warp * 2.6, 7, 0.6)
    hot = fbm(p * 1.4 + warp * 3.2 + 20, 6, 0.6)
    color = ramp(gas, [(0.3, 0x0A0D33), (0.45, 0x14406A), (0.55, 0x1E8C92), (0.66, 0xE0A45C), (0.8, 0xFFE8B8)])
    pink = smooth(0.5, 0.75, hot)[..., None]
    color = color * (1 - pink * 0.75) + np.array([0.85, 0.22, 0.52]) * pink * 0.75
    alpha = smooth(0.34, 0.66, gas) * 0.95 + smooth(0.5, 0.8, hot) * 0.4
    # three pillars of dark dust rising from below, their tops lit from above
    y, x = np.mgrid[0:H, 0:W].astype(np.float32)
    wob = (fbm(p * 3.0, 6, 0.6) - 0.5) * 210 + (fbm(p * 11, 4) - 0.5) * 55
    body = np.zeros((H, W), np.float32)
    for cx, top, wide, lean in ((210, 640, 135, 0.10), (470, 900, 95, -0.06), (720, 1110, 110, -0.16)):
        t = np.clip((y - top) / (H - top), 0, 1)
        axis = cx + (y - top) * lean + wob * 0.55
        half = wide * (0.42 + 0.9 * t ** 1.7) + wob * 0.35
        head = np.sqrt((x - axis) ** 2 + (np.minimum(y - top - wob * 0.6, 0) * 1.15) ** 2)
        body = np.maximum(body, smooth(half + 7, half - 7, head))
    soft = gaussian_filter(body, 9)
    rim = np.clip(soft - np.roll(soft, 22, 0), 0, 1) * body
    rim = np.clip(rim * 3.2, 0, 1)
    dust = ramp(fbm(p * 5 + warp, 6, 0.62), [(0.35, 0x0B0506), (0.55, 0x2A130F), (0.72, 0x6A3420)])
    edge = gaussian_filter(rim, 14)
    color = color + np.array([1.0, 0.72, 0.42]) * (edge * (1 - body) * 1.6)[..., None]
    color = color * (1 - body[..., None]) + (dust + np.array([1.0, 0.78, 0.48]) * rim[..., None]) * body[..., None]
    alpha = np.clip(np.maximum(alpha, body) + edge, 0, 1)
    fade = smooth(0, 320, y) * smooth(0, 90, x) * smooth(W, W - 90, x)
    alpha *= np.maximum(fade, body)
    for _ in range(46):   # newborn stars with their spikes
        sx, sy, s = rng.uniform(40, W - 40), rng.uniform(40, H * 0.7), rng.uniform(1.2, 3.4) ** 2 / 3
        dx, dy = x - sx, y - sy
        near = (np.abs(dx) < 70) & (np.abs(dy) < 70)
        g = np.exp(-(dx[near] ** 2 + dy[near] ** 2) / (s * s * 2)) + 0.5 * (np.exp(-np.abs(dx[near]) / (s * 7) - (dy[near] / 1.1) ** 2) + np.exp(-np.abs(dy[near]) / (s * 7) - (dx[near] / 1.1) ** 2))
        color[near] += g[:, None] * np.array([0.85, 0.92, 1.0]); alpha[near] = np.clip(alpha[near] + g, 0, 1)
    save(np.dstack([color, alpha]), 'nebula', 82)

def supernova():
    S = 1000
    y, x = np.mgrid[0:S, 0:S].astype(np.float32)
    u, v = (x - S / 2) / (S / 2), (y - S / 2) / (S / 2)
    r = np.sqrt(u * u + v * v)
    p = np.stack([u * 3.4, v * 3.4, u * 0], -1)
    warp = np.stack([fbm(p + 4, 5), fbm(p + 14, 5), u * 0], -1) - 0.5
    f = 1 - np.abs(fbm(p * 1.5 + warp * 3.0, 6, 0.6) * 2 - 1)
    f2 = 1 - np.abs(fbm(p * 2.6 + warp * 2.0 + 30, 6, 0.6) * 2 - 1)
    rw = r + (fbm(p * 1.2 + 50, 5) - 0.5) * 0.42
    shell = np.exp(-((rw - 0.62) / 0.17) ** 2)
    inner = np.exp(-((rw - 0.3) / 0.24) ** 2)
    red = smooth(0.80, 0.97, f) * shell; teal = smooth(0.82, 0.98, f2) * (inner * 0.9 + shell * 0.35)
    glow = np.exp(-(r / 0.35) ** 2) * 0.35 + np.exp(-(r / 0.05) ** 2) * 1.3
    rgb = (red[..., None] * np.array([1.0, 0.36, 0.16]) * 1.35 + teal[..., None] * np.array([0.25, 0.9, 1.0]) * 1.1
           + (smooth(0.93, 1.0, f) * shell)[..., None] * np.array([1.0, 0.85, 0.5])
           + (shell * 0.22 * fbm(p * 2, 5))[..., None] * np.array([0.75, 0.25, 0.55]) + glow[..., None] * np.array([0.75, 0.86, 1.0]))
    a = np.clip(rgb.max(-1) * 1.25, 0, 1) * smooth(1.0, 0.86, r)
    save(np.dstack([rgb / np.maximum(a, 1e-3)[..., None] * 1.0, a]), 'supernova', 84)

def blackhole():
    """Light paths round a black hole, traced back from the eye; the glowing disc is bent over and under it."""
    S = 880
    tilt = np.radians(7.5); roll = np.radians(-10)
    y, x = np.mgrid[0:S, 0:S].astype(np.float32)
    u = (x + 0.5 - S / 2) / (S / 2); v = -(y + 0.5 - S / 2) / (S / 2)
    u, v = u * np.cos(roll) - v * np.sin(roll), u * np.sin(roll) + v * np.cos(roll)
    D, fov = 40.0, 0.36
    eye = np.array([0, D * np.sin(tilt), D * np.cos(tilt)], np.float32)
    fwd = -eye / D; right = np.array([1, 0, 0], np.float32); up = np.cross(right, fwd).astype(np.float32)
    d = fwd + (u[..., None] * right + v[..., None] * up) * fov
    d = (d / np.linalg.norm(d, axis=-1, keepdims=True)).reshape(-1, 3).astype(np.float32)
    pos = np.tile(eye, (S * S, 1)); vel = d.copy()
    h2 = np.sum(np.cross(pos, vel) ** 2, -1)
    color = np.zeros((S * S, 3), np.float32); trans = np.ones(S * S, np.float32)
    caught = np.zeros(S * S, bool)
    live = np.arange(S * S)
    for step in range(700):
        p, w = pos[live], vel[live]
        r2 = np.sum(p * p, -1); r = np.sqrt(r2)
        dt = np.clip(0.055 * r, 0.04, 1.6)[:, None]
        w = w + (-1.5 * h2[live] / (r2 * r2 * r))[:, None] * p * dt
        new = p + w * dt
        cross = (p[:, 1] * new[:, 1]) < 0
        if cross.any():
            i = live[cross]
            f = (p[cross, 1] / (p[cross, 1] - new[cross, 1]))[:, None]
            at = p[cross] + (new[cross] - p[cross]) * f
            rad = np.sqrt(at[:, 0] ** 2 + at[:, 2] ** 2)
            on = (rad > 2.5) & (rad < 12)
            i, at, rad = i[on], at[on], rad[on]
            ang = np.arctan2(at[:, 2], at[:, 0])
            swirl = ang * 1.0 + 9.0 / np.sqrt(rad)
            q = np.stack([rad * 2.2, np.cos(swirl) * 2.4, np.sin(swirl) * 2.4], -1)
            tex = fbm(q, 5, 0.62)
            heat = np.clip((12 - rad) / 9.3, 0, 1)
            col = ramp(heat, [(0, 0x3A0A02), (0.35, 0xB8330A), (0.6, 0xFF8A1E), (0.82, 0xFFD27A), (1, 0xFFF6E0)])
            beam = 1.0 - 0.62 * np.cos(ang) * np.sqrt(2.6 / rad)        # the side coming at us burns brighter
            bright = (0.25 + 2.3 * smooth(0.3, 0.75, tex)) * beam * (0.25 + 1.5 * heat ** 1.4)
            a = np.clip((0.35 + 0.9 * smooth(0.35, 0.65, tex)) * smooth(2.5, 3.0, rad) * smooth(12, 8, rad), 0, 1)
            color[i] += (trans[i] * a * bright)[:, None] * col
            trans[i] *= 1 - a
        pos[live], vel[live] = new, w
        r = np.linalg.norm(new, axis=-1)
        fell = r < 1.02; gone = (r > D + 4) & (np.sum(new * w, -1) > 0)
        caught[live[fell]] = True
        live = live[~(fell | gone)]
        if len(live) == 0: break
    caught[live] = True
    # the stars behind, smeared into arcs by the bending
    out = norm(vel).astype(np.float32)
    far = noise(out * 140) ** 14 * 5.0
    haze = smooth(0.5, 0.85, fbm(out * 2.5, 5, 0.6))
    sky = (far[:, None] * np.array([0.85, 0.9, 1.0]) + haze[:, None] * np.array([0.13, 0.07, 0.22])) * (~caught)[:, None]
    color += sky * trans[:, None]
    img = color.reshape(S, S, 3).astype(np.float32)
    bloom = sum(gaussian_filter(np.clip(img - 0.55, 0, None), (s, s, 0)) * k for s, k in ((3, 0.5), (12, 0.45), (36, 0.4)))
    img = 1 - np.exp(-(img + bloom) * 1.15)
    rr = np.sqrt((x - S / 2) ** 2 + (y - S / 2) ** 2) / (S / 2)
    hole = (caught & (trans > 0.05)).reshape(S, S)
    alpha = np.clip(img.max(-1) * 2.5 + gaussian_filter(hole.astype(np.float32), 1.0), 0, 1)
    alpha = np.maximum(alpha, smooth(0.5, 0.3, rr)) * smooth(1.0, 0.8, rr)
    save(np.dstack([img, alpha]), 'blackhole', 88)

def wormhole():
    S = 900
    y, x = np.mgrid[0:S, 0:S].astype(np.float32)
    u, v = (x - S / 2) / (S / 2), (y - S / 2) / (S / 2)
    r = np.sqrt(u * u + v * v) + 1e-4
    a = np.arctan2(v, u)
    depth = 0.32 / r
    tw = a + depth * 2.4
    q = np.stack([np.cos(tw) * 3.2, np.sin(tw) * 3.2, depth * 5.5], -1)
    n = fbm(q, 6, 0.6)
    streak = (1 - np.abs(fbm(q * np.array([2.4, 2.4, 0.5]), 5) * 2 - 1)) ** 7
    color = ramp(n, [(0.3, 0x050018), (0.48, 0x2A12A0), (0.6, 0x00A8E8), (0.72, 0xB04CFF), (0.85, 0xBFD8FF)])
    color += streak[..., None] * np.array([0.6, 0.85, 1.0]) * 0.9
    mouth = np.exp(-(r / 0.13) ** 2)
    color += mouth[..., None] * np.array([1.0, 0.97, 0.9]) * 0.7 + np.exp(-(r / 0.32) ** 2)[..., None] * np.array([0.3, 0.5, 0.9]) * 0.6
    save(np.dstack([color, smooth(1.0, 0.62, r)]), 'wormhole', 82)

def galaxy():
    S = 1000
    y, x = np.mgrid[0:S, 0:S].astype(np.float32)
    u, v = (x - S / 2) / (S / 2), (y - S / 2) / (S / 2)
    r = np.sqrt(u * u + v * v) + 1e-4
    a = np.arctan2(v, u)
    p = np.stack([u * 6, v * 6, u * 0], -1)
    wind = a * 2 - np.log(r + 0.04) * 6.4 + (fbm(p, 5) - 0.5) * 3.2
    arm = (0.5 + 0.5 * np.cos(wind)) ** 2.4
    lane = (0.5 + 0.5 * np.cos(wind + 1.25)) ** 6 * smooth(0.45, 0.7, fbm(p * 2.6 + 9, 5))
    disc = np.exp(-r / 0.34) * smooth(1.0, 0.55, r)
    core = np.exp(-(r / 0.11) ** 2)
    rgb = (disc * arm * (0.5 + 1.2 * fbm(p * 4, 5)))[..., None] * np.array([0.45, 0.62, 1.0]) * 2.2
    rgb += disc[..., None] * np.array([0.55, 0.42, 0.55]) * 0.7 + core[..., None] * np.array([1.0, 0.86, 0.62]) * 1.6
    knots = smooth(0.70, 0.82, fbm(p * 7 + 3, 4)) * arm * disc * 4
    rgb += knots[..., None] * np.array([1.0, 0.38, 0.62])
    rgb *= (1 - lane * 0.75 * smooth(0.08, 0.2, r))[..., None]
    spark = (rng.random((S, S)) > 0.9965) * disc * 3
    rgb += gaussian_filter(spark.astype(np.float32), 0.7)[..., None] * 2.5
    rgb = 1 - np.exp(-rgb * 1.35)
    al = np.clip(rgb.max(-1) * 1.4, 0, 1) * smooth(1.0, 0.8, r)
    save(np.dstack([rgb / np.maximum(al, 0.35)[..., None], al]), 'galaxy', 84)

def comet():
    W, H = 700, 1400
    y, x = np.mgrid[0:H, 0:W].astype(np.float32)
    hx, hy = 180.0, 1130.0
    axis = norm(np.array([0.36, -0.93])); side = np.array([-axis[1], axis[0]])
    along = (x - hx) * axis[0] + (y - hy) * axis[1]
    across = (x - hx) * side[0] + (y - hy) * side[1]
    t = np.clip(along / 1150, 0, 1)
    streak = fbm(np.stack([across / (9 + t * 40), along / 260, along * 0], -1), 5, 0.6)
    ion = np.exp(-(across / (10 + 55 * t)) ** 2) * (1 - t) ** 0.8 * (along > 0) * (0.35 + 1.4 * streak)
    bend = across + 130 * t ** 2
    dusty = np.exp(-(bend / (24 + 190 * t)) ** 2) * (1 - t) ** 1.3 * (along > 0) * (0.45 + 1.1 * fbm(np.stack([x / 60, y / 90, x * 0], -1), 5))
    d = np.sqrt((x - hx) ** 2 + (y - hy) ** 2)
    coma = np.exp(-(d / 62) ** 2) * 1.2 + np.exp(-d / 40) * 0.6 + np.exp(-(d / 13) ** 2) * 2
    rgb = ion[..., None] * np.array([0.3, 0.68, 1.0]) + dusty[..., None] * np.array([1.0, 0.84, 0.6]) * 0.75 + coma[..., None] * np.array([0.75, 0.97, 0.95])
    a = np.clip(rgb.max(-1) * 1.2, 0, 1)
    fade = smooth(0, 60, x) * smooth(W, W - 60, x) * smooth(0, 90, y) * smooth(H, H - 60, y)
    save(np.dstack([rgb / np.maximum(a, 0.3)[..., None], a * fade]), 'comet', 84)

# ------------------------------------------------------------------ places to stand
def ridge(w, base, amp, freqs, seed):
    x = np.arange(w)
    p = np.stack([x / freqs, np.full(w, seed * 7.3), np.zeros(w)], -1).astype(np.float32)
    return base - amp * (np.abs(fbm(p, 6, 0.55) - 0.5) * 3.2)

def launchpad():
    W, H, S = 1080, 760, 2
    im = Image.new('RGBA', (W * S, H * S), (0, 0, 0, 0)); d = ImageDraw.Draw(im)
    def P(pts, c): d.polygon([(x * S, y * S) for x, y in pts], fill=c)
    def L(a, b, c, w): d.line([(a[0] * S, a[1] * S), (b[0] * S, b[1] * S)], fill=c, width=int(w * S))
    for base, amp, scale, col, seed in ((520, 60, 190, (34, 44, 78, 255), 1), (560, 40, 120, (22, 30, 52, 255), 2)):
        r = ridge(W, base, amp, scale, seed)
        P([(0, H)] + [(i, r[i]) for i in range(0, W, 4)] + [(W, r[-1]), (W, H)], col)
    P([(0, 590), (W, 590), (W, H), (0, H)], (16, 20, 30, 255))
    # the pad and its flame trench
    P([(250, 612), (830, 612), (900, 668), (180, 668)], (70, 74, 86, 255))
    P([(180, 668), (900, 668), (900, 700), (180, 700)], (44, 47, 58, 255))
    P([(455, 612), (625, 612), (660, 700), (420, 700)], (12, 12, 16, 255))
    for x in range(200, 890, 46): P([(x, 668), (x + 22, 668), (x + 14, 682), (x - 8, 682)], (214, 162, 40, 255))
    # service tower, to the left of where the rocket stands
    steel, dim = (150, 62, 46, 255), (96, 40, 34, 255)
    for x in (300, 392): L((x, 640), (x, 60), steel, 9)
    for k, yy in enumerate(range(640, 80, -46)):
        L((300, yy), (392, yy), steel, 4); L((300, yy), (392, yy - 46), dim, 3); L((392, yy), (300, yy - 46), dim, 3)
    for yy in (170, 330, 470):
        L((392, yy), (478, yy + 6), (190, 196, 210, 255), 9); L((392, yy - 30), (468, yy + 4), dim, 3)
    P([(290, 40), (402, 40), (402, 62), (290, 62)], steel); L((346, 40), (346, 4), (190, 196, 210, 255), 3)
    for x, top in ((110, 190), (975, 170)):   # floodlight masts
        L((x, 640), (x, top), (110, 116, 132, 255), 6)
        P([(x - 26, top - 16), (x + 26, top - 16), (x + 26, top + 4), (x - 26, top + 4)], (230, 236, 255, 255))
    for cx, r in ((770, 44), (878, 34)):      # fuel tanks
        d.ellipse([(cx - r) * S, (596 - r * 2) * S, (cx + r) * S, 596 * S], fill=(58, 64, 80, 255))
        for k in range(1, 14):   # round them off: lit from the upper left
            t = k / 14; rr = r * (1 - t); mx, my = cx - r * 0.38 * t, 596 - r - r * 0.38 * t
            v = int(70 + 180 * t ** 0.7)
            d.ellipse([(mx - rr) * S, (my - rr) * S, (mx + rr) * S, (my + rr) * S], fill=(v - 12, v - 6, v + 4, 255))
        for lx in (-r * 0.6, r * 0.6): L((cx + lx, 590), (cx + lx, 612), (90, 94, 108, 255), 4)
    a = np.asarray(im.resize((W, H), Image.LANCZOS), np.float32) / 255
    grain = fbm(flat(W, H, 9.0), 4)
    a[..., :3] *= (0.8 + 0.4 * grain)[..., None]
    save(a, 'pad', 86)

def new_world():
    """The ground of the world at the journey's end: ranges in the haze, a mirror lake, crystals."""
    W, H = 1080, 900
    y, x = np.mgrid[0:H, 0:W].astype(np.float32)
    rgb = np.zeros((H, W, 3), np.float32); a = np.zeros((H, W), np.float32)
    tex = fbm(flat(W, H, 40.0), 6, 0.62)
    for base, amp, scale, lo, hi, seed in ((300, 150, 230, 0x46306E, 0xB784C4, 3), (380, 110, 170, 0x2A1D52, 0x7C5A9E, 4), (470, 70, 120, 0x140F33, 0x45356E, 5)):
        r = gaussian_filter(ridge(W, base, amp, scale, seed), 0.6)
        m = np.clip(y - r[None, :], 0, 1)
        slope = np.gradient(gaussian_filter(r, 3))
        light = np.clip(0.5 - slope[None, :] * 0.5, 0, 1) * smooth(170, 0, y - r[None, :]) + (tex - 0.5) * 0.9
        col = ramp(np.clip(light, 0, 1), [(0, lo), (1, hi)])
        rgb = rgb * (1 - m[..., None]) + col * m[..., None]; a = np.maximum(a, m)
    lake = smooth(528, 534, y)
    ripple = fbm(np.stack([x / 80, (y - 530) / 5.0, x * 0], -1), 4)
    water = ramp(np.clip((y - 530) / 190 + (ripple - 0.5) * 0.9, 0, 1), [(0, 0x8E6FB8), (0.4, 0x35316E), (1, 0x12122E)])
    water += (smooth(0.68, 0.8, ripple) * 0.35)[..., None] * np.array([0.6, 0.85, 1.0])
    rgb = rgb * (1 - lake[..., None]) + water * lake[..., None]; a = np.maximum(a, lake)
    shore = gaussian_filter(ridge(W, 700, 30, 90, 8), 0.6)
    m = np.clip(y - shore[None, :], 0, 1)
    soil = ramp(fbm(flat(W, H, 14.0, 4.0), 5, 0.65), [(0.3, 0x0C0A1C), (0.6, 0x2B2048), (0.8, 0x52407A)])
    soil *= (1 - smooth(700, 900, y) * 0.55)[..., None]
    rgb = rgb * (1 - m[..., None]) + soil * m[..., None]; a = np.maximum(a, m)
    im = Image.fromarray((np.clip(np.dstack([rgb, a]), 0, 1) * 255).astype(np.uint8), 'RGBA')
    d = ImageDraw.Draw(im)
    spots = []
    for cx, base, size in ((90, 760, 1.5), (210, 790, 0.8), (980, 750, 1.7), (870, 800, 0.9), (700, 850, 0.7), (330, 865, 1.0)):
        for dx, hh, lean, ww in ((-30, 70, -18, 17), (0, 130, 4, 22), (28, 88, 24, 16), (50, 46, 34, 11)):
            bx, hh, ww, lean = cx + dx * size, hh * size, ww * size, lean * size
            d.polygon([(bx - ww, base), (bx - ww * 0.4 + lean, base - hh * 0.85), (bx + lean, base - hh), (bx, base)], fill=(150, 245, 255, 255))
            d.polygon([(bx, base), (bx + lean, base - hh), (bx + ww * 0.55 + lean, base - hh * 0.8), (bx + ww, base)], fill=(38, 120, 190, 255))
        spots.append((cx, base - 60 * size, 70 * size))
    out = np.asarray(im, np.float32) / 255
    rgb, a = out[..., :3], out[..., 3]
    for cx, cy, s in spots:
        g = np.exp(-(((x - cx) ** 2 + (y - cy) ** 2) / (s * s)))
        rgb = rgb + g[..., None] * np.array([0.1, 0.55, 0.7]) * 0.55
        a = np.maximum(a, g * 0.45)
    save(np.dstack([rgb, a]), 'world', 86)

# ------------------------------------------------------------------ the ships
def rasterise(W, H, scale, yaw, name_list):
    """Draws the meshes in F.tris (x along the ship, nose first), standing upright, and lights them."""
    SS = 3
    P = np.array([t[0] for t in F.tris]); N = np.array([t[1] for t in F.tris]); mats = np.array([t[2] for t in F.tris])
    cy, sy = np.cos(yaw), np.sin(yaw)
    def stand(v):
        side, up, near = v[..., 2], v[..., 0], v[..., 1]
        return np.stack([side * cy + near * sy, up, -side * sy + near * cy], -1)
    V, NV = stand(P), stand(N)
    screen = np.stack([W * SS / 2 + V[..., 0] * scale * SS, H * SS / 2 - V[..., 1] * scale * SS, V[..., 2]], -1)
    zb, ids, out = F.raster(screen, W * SS, H * SS, np.concatenate([NV, V, P], -1))
    m = ids >= 0
    n = norm(out[m][:, :3]); pm = out[m][:, 6:9]
    n = np.where((n[:, 2] < 0)[:, None], -n, n)
    mat = mats[ids[m]]
    base = np.array(name_list)
    albedo = base[mat][:, :3].copy(); gloss = base[mat][:, 3]
    return m, n, pm, mat, albedo, gloss, SS

def light(m, n, albedo, gloss, SS, W, H, glow, name):
    sun = norm(np.array([-0.62, 0.45, 0.64])); view = np.array([0.0, 0, 1])
    ndl = np.clip(n @ sun, 0, 1)
    rim = np.clip(n @ norm(np.array([0.85, -0.25, -0.1])), 0, 1) ** 2
    col = albedo * (0.16 + 0.95 * ndl)[:, None] + rim[:, None] * np.array([0.25, 0.45, 0.85]) * 0.8
    half = norm(sun + view)
    col += (np.clip(n @ half, 0, 1) ** 60 * gloss)[:, None] * 0.9
    fres = (1 - np.clip(n[:, 2], 0, 1)) ** 3
    col += (fres * gloss * 0.5)[:, None] * np.array([0.55, 0.7, 1.0])
    col = col + glow
    img = np.zeros((H * SS, W * SS, 4), np.float32); img[m, :3] = np.clip(col, 0, 1); img[m, 3] = 1
    img[..., :3] *= img[..., 3:]
    img = img.reshape(H, SS, W, SS, 4).mean((1, 3))
    img[..., :3] /= np.maximum(img[..., 3:], 1e-4)
    save(img, name, 92)

WHITE, RED, DARK, STEEL, GOLD, GLASS = range(6)
PAINT = [(0.91, 0.92, 0.95, 0.45), (0.82, 0.14, 0.12, 0.45), (0.10, 0.11, 0.14, 0.25), (0.55, 0.58, 0.64, 0.9), (0.93, 0.66, 0.2, 0.8), (0.05, 0.2, 0.38, 1.0)]

def rocket():
    F.tris.clear()
    # core: nose to tail along x, 0 at the middle
    x = np.concatenate([np.linspace(30, 18, 24)])
    F.revolve(np.linspace(30, 17, 26), 3.5 * np.clip((30 - np.linspace(30, 17, 26)) / 13, 0.002, 1) ** 0.55, 0, 0, WHITE, 'b', 56)
    F.revolve(np.linspace(17, -20, 40), np.full(40, 3.5), 0, 0, WHITE, 'b', 56)
    F.revolve([-20, -22, -23], [3.5, 3.2, 2.9], 0, 0, DARK, 'b', 56)
    F.revolve([-23, -24.5, -27], [1.5, 1.9, 2.7], 0, 0, STEEL, 'b', 40)
    F.revolve([34, 30], [0.03, 0.25], 0, 0, STEEL, 'b', 8)
    for ang in (np.pi / 2, -np.pi / 2, 0, np.pi):   # four fins
        radial = np.array([0, np.cos(ang), np.sin(ang)])
        root = np.array([-10.0, 0, 0]) + radial * 3.2; tip = np.array([-20.0, 0, 0]) + radial * 8.4
        span = 2 if abs(np.cos(ang)) > 0.5 else 1
        F.foil(root, tip, 12.0, 4.6, 0.05, RED, 'b', span)
    m, n, pm, mat, albedo, gloss, SS = rasterise(360, 900, 13.0, np.radians(-22), PAINT)
    ax, side, front = pm[:, 0], pm[:, 2], pm[:, 1]
    body = (mat == WHITE)
    theta = np.arctan2(side, front)
    albedo[body & (ax > 25.2)] = (0.82, 0.14, 0.12)
    for at, wd, colr in ((17.0, 0.55, (0.93, 0.66, 0.2)), (-6.0, 1.5, (0.10, 0.11, 0.14)), (-18.4, 0.5, (0.82, 0.14, 0.12))):
        albedo[body & (np.abs(ax - at) < wd)] = colr
    albedo[body & (np.abs(((ax + 2) % 7.4) - 3.7) < 0.06)] *= 0.72
    albedo[body] *= (1 - 0.05 * (np.sin(theta[body] * 18) > 0.95))[:, None]
    glow = np.zeros_like(albedo)
    # three round windows down the front, lit from inside
    for wy, rad in ((12.6, 1.35), (8.4, 1.1), (4.6, 0.9)):
        d = np.sqrt((ax - wy) ** 2 + (side - 0.0) ** 2) / rad
        facing = body & (front > 0)
        albedo[facing & (d < 1.35)] = (0.55, 0.58, 0.64); gloss[facing & (d < 1.35)] = 0.9
        pane = facing & (d < 1.0)
        albedo[pane] = (0.05, 0.10, 0.18); gloss[pane] = 1.0
        glow[pane] = np.array([1.0, 0.78, 0.42]) * np.clip(1.05 - d[pane], 0, 1)[:, None] * 0.9
    # the name, reading down the hull
    im = Image.new('L', (900, 220), 0)
    ImageDraw.Draw(im).text((450, 110), 'MBS', fill=255, font=ImageFont.load_default(size=190), anchor='mm', stroke_width=4, stroke_fill=255)
    text = np.asarray(im, np.float32) / 255
    tu = ((3.0 - ax) / 10.0 * 899).astype(int); tv = ((2.0 - side) / 4.0 * 219).astype(int)
    on = body & (front > 0) & (tu >= 0) & (tu < 900) & (tv >= 0) & (tv < 220)
    k = np.zeros(len(ax)); k[on] = text[tv[on], tu[on]]
    albedo = albedo * (1 - k[:, None]) + np.array([0.05, 0.12, 0.34]) * k[:, None]
    light(m, n, albedo, gloss, SS, 360, 900, glow, 'rocket')

def booster():
    F.tris.clear()
    F.revolve(np.linspace(17, 10, 16), 1.9 * np.clip((17 - np.linspace(17, 10, 16)) / 7, 0.002, 1) ** 0.6, 0, 0, RED, 'b', 40)
    F.revolve([10, -20], [1.9, 1.9], 0, 0, WHITE, 'b', 40)
    F.revolve([-20, -21.5], [1.9, 1.6], 0, 0, DARK, 'b', 40)
    F.revolve([-21.5, -24.5], [0.9, 1.5], 0, 0, STEEL, 'b', 30)
    m, n, pm, mat, albedo, gloss, SS = rasterise(90, 640, 13.0, 0.0, PAINT)
    albedo[(mat == WHITE) & (np.abs(pm[:, 0] + 4) < 0.6)] = (0.10, 0.11, 0.14)
    light(m, n, albedo, gloss, SS, 90, 640, 0, 'booster')

def station():
    F.tris.clear()
    F.revolve(np.linspace(-9, 9, 10), np.full(10, 1.4), 0, 0, WHITE, 'b', 24)
    F.revolve([11.5, 9], [0.6, 1.4], 0, 0, GOLD, 'b', 24); F.revolve([-9, -11], [1.4, 0.8], 0, 0, STEEL, 'b', 24)
    def slab(x0, x1, z0, z1, y, mat):
        q = np.array([[x0, y, z0], [x1, y, z0], [x1, y, z1], [x0, y, z1]], float)
        nr = np.array([[0.25, 0.9, 0.35]] * 3, float)
        for a, b, c in ((0, 1, 2), (0, 2, 3)): F.tris.append((q[[a, b, c]], nr, mat, 'b'))
    slab(-0.4, 0.4, -22, 22, 0.6, STEEL)
    for z in (-21, -16, -11, 6.5, 11.5, 16.5):
        for x0, x1 in ((-10.5, -1.0), (1.0, 10.5)):
            slab(x0, x1, z, z + 4.3, 1.0, GLASS)
    for z in (-4.5, 4.5): F.revolve([-3, 3], [1.0, 1.0], 0, z, WHITE, 'b', 20)
    m, n, pm, mat, albedo, gloss, SS = rasterise(620, 420, 13.0, np.radians(14), PAINT)
    grid = (mat == GLASS) & ((np.abs((pm[:, 0] % 1.2) - 0.6) > 0.52) | (np.abs((pm[:, 2] % 1.1) - 0.55) > 0.47))
    albedo[grid] = (0.75, 0.6, 0.3)
    light(m, n, albedo, gloss, SS, 620, 420, 0, 'station')

if __name__ == '__main__':
    for job in (rocket, booster, station, stars, earth, moon, mars, rocks, jupiter, saturn, comet, nebula, supernova,
                blackhole, wormhole, galaxy, launchpad, new_world):
        job()
