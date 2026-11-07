"""Glyph asset pipeline: re-pixelates three soft AI "pixel art" images.
Run: py process_assets.py      (needs Pillow + numpy; writes ../source and ../processed only)

Per image: measure the true cell size (edge-aligned lattice seed, then minimum
per-cell reconstruction error), take the median of each cell's centre, merge
colours with Ward clustering to a fixed palette, enlarge only by whole-number
nearest-neighbour. Everything downstream works on the native-grid index arrays.
"""
import os, shutil
import numpy as np
from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
SRC, OUT = os.path.join(ROOT, "source"), os.path.join(ROOT, "processed")
INPUTS = {"icon_source.png": r"%USERPROFILE%\Desktop\main",
          "empty_shelf_source.png": r"%USERPROFILE%\Desktop\shell",
          "candle_source.png": r"%USERPROFILE%\Desktop\candle"}
BG_GIF = (0x3A, 0x2C, 0x5E)
BG_LAUNCHER = (0x1E, 0x17, 0x33)
REPORT = {}


def hexc(c): return "#%02X%02X%02X" % tuple(int(v) for v in c)


def is_mag(a):
    """magenta-ish (pure or tinted): min(r,b) well above g, r~b."""
    a = np.asarray(a).astype(int)
    return (np.minimum(a[..., 0], a[..., 2]) - a[..., 1] >= 70) & (abs(a[..., 0] - a[..., 2]) <= 60)


def load(p): return np.asarray(Image.open(p).convert("RGB"))


def save(arr, name):
    Image.fromarray(np.asarray(arr).astype(np.uint8)).save(os.path.join(OUT, name))


def up(arr, s): return np.repeat(np.repeat(arr, s, 0), s, 1)


# ---------- measuring the grid ----------
def edge_w(im, axis, thr=40):
    d = np.abs(np.diff(im.astype(float), axis=axis)).sum(2)
    a = d if axis == 1 else d.T
    pk = (a > thr) & (a >= np.roll(a, 1, 1)) & (a > np.roll(a, -1, 1))
    return (a * pk).sum(0)


def seed_phase(w, c, tol=1.2):
    pos = np.arange(len(w)) + 1.0
    best = (-1, 0.0)
    for ph in np.arange(0, c, 0.1):
        r = ((pos - ph + c / 2) % c) - c / 2
        v = w[np.abs(r) <= tol].sum() / max(w.sum(), 1)
        if v > best[0]: best = (v, ph)
    return best  # (edge-alignment fraction, phase)


def bounds(n, c, p):
    b = np.round(np.arange(p - c * (int(p // c) + 1), n + c, c)).astype(int)
    b = np.unique(np.clip(b, 0, n))
    if len(b) > 2 and b[1] - b[0] < 0.5 * c: b = np.delete(b, 1)
    if len(b) > 2 and b[-1] - b[-2] < 0.5 * c: b = np.delete(b, -2)
    return b


def prep(im):
    f = im.astype(float)
    pad = lambda x: np.pad(x.cumsum(0).cumsum(1), ((1, 0), (1, 0), (0, 0)))
    return pad(f), pad(f * f), edge_w(im, 1), edge_w(im, 0)


def recon_err(P, H, W, c, px, py):
    """RMS within-cell deviation (how well one flat colour per cell explains the image)."""
    cs, cs2 = P[:2]
    bx, by = bounds(W, c, px), bounds(H, c, py)
    box = lambda C: (lambda A: A[1:, 1:] - A[:-1, 1:] - A[1:, :-1] + A[:-1, :-1])(C[np.ix_(by, bx)])
    n = (np.diff(by)[:, None] * np.diff(bx)[None, :])[..., None]
    t, t2 = box(cs), box(cs2)
    return np.sqrt((t2 - t * t / n).sum() / (n.sum() * 3))


def fit_phases(im, c, P=None):
    """edge-seeded phases, refined by coordinate descent on reconstruction error."""
    P = P or prep(im); H, W, _ = im.shape
    px, py = seed_phase(P[2], c)[1], seed_phase(P[3], c)[1]
    best = recon_err(P, H, W, c, px, py)
    for _ in range(2):
        for ph in np.arange(0, c, 0.5):
            e = recon_err(P, H, W, c, ph, py)
            if e < best: best, px = e, ph
        for ph in np.arange(0, c, 0.5):
            e = recon_err(P, H, W, c, px, ph)
            if e < best: best, py = e, ph
    return px, py, best


def measure(im, lo, hi):
    """cell size = argmin over c of (RMS reconstruction error / sqrt(c)); the divisor offsets the
    trivial bias towards tiny cells. Returns c, px, py, edge-alignment fraction."""
    P = prep(im)
    res = [(fit_phases(im, c, P)[2] / c ** 0.5, c) for c in np.arange(lo, hi, 0.05)]
    c = min(res)[1]
    px, py, _ = fit_phases(im, c, P)
    fx, fy = seed_phase(P[2], c)[0], seed_phase(P[3], c)[0]
    return c, px, py, (fx + fy) / 2


def sample(im, c, px, py):
    """median of the centre 50% of every cell -> (h, w, 3) uint8."""
    H, W, _ = im.shape
    bx, by = bounds(W, c, px), bounds(H, c, py)
    out = np.zeros((len(by) - 1, len(bx) - 1, 3), np.uint8)
    for i in range(len(by) - 1):
        for j in range(len(bx) - 1):
            y0, y1, x0, x1 = by[i], by[i + 1], bx[j], bx[j + 1]
            my, mx = int((y1 - y0) * .25), int((x1 - x0) * .25)
            core = im[y0 + my:max(y0 + my + 1, y1 - my), x0 + mx:max(x0 + mx + 1, x1 - mx)]
            out[i, j] = np.median(core.reshape(-1, 3), 0)
    return out


# ---------- palette ----------
def ward(cols, K):
    """merge near-duplicate colours (Ward, sqrt-count weights so small accents survive)."""
    q = (cols.reshape(-1, 3) // 8 * 8 + 4).astype(float)
    C, inv, n = np.unique(q, axis=0, return_inverse=True, return_counts=True)
    sums = C * n[:, None]; n = n.astype(float)
    while len(C) > K:
        d = ((C[:, None] - C[None]) ** 2).sum(2)
        w = np.sqrt(n)
        cost = d * (w[:, None] * w[None]) / (w[:, None] + w[None])
        np.fill_diagonal(cost, np.inf)
        i, j = sorted(divmod(int(cost.argmin()), len(C)))
        sums[i] += sums[j]; n[i] += n[j]; C[i] = sums[i] / n[i]
        C, sums, n = np.delete(C, j, 0), np.delete(sums, j, 0), np.delete(n, j)
    return np.round(C).astype(int)


def to_idx(cells, pal):
    d = ((cells[..., None, :].astype(int) - pal[None, None]) ** 2).sum(-1)
    return d.argmin(-1)


def n_colors(rgb, alpha=None):
    a = rgb.reshape(-1, 3) if alpha is None else rgb[alpha > 0]
    return len(np.unique(a, axis=0))


# ---------- icon ----------
def do_icon():
    im = load(f"{SRC}/icon_source.png")
    c, px, py, fr = measure(im[100:1100, 280:940], 13, 17.5)
    px, py, _ = fit_phases(im, c)
    cells = sample(im, c, px, py)
    pal = ward(cells, 8)
    idx = to_idx(cells, pal)
    bg = np.bincount(idx.ravel()).argmax()
    pal_bg = pal[bg]
    rgb = pal[idx].astype(np.uint8)
    save(rgb, "icon_native.png")
    mark = idx != bg
    ys, xs = np.where(mark)
    y0, y1, x0, x1 = ys.min(), ys.max() + 1, xs.min(), xs.max() + 1
    h, w = y1 - y0, x1 - x0
    mrgb = rgb[y0:y1, x0:x1]; ma = mark[y0:y1, x0:x1]

    def place(size, box):  # whole-number scale, never exceeding `box`, centred
        s = max(1, int(box // max(h, w)))
        rgba = np.zeros((size, size, 4), np.uint8)
        oy, ox = (size - h * s) // 2, (size - w * s) // 2
        rgba[oy:oy + h * s, ox:ox + w * s, :3] = up(mrgb, s)
        rgba[oy:oy + h * s, ox:ox + w * s, 3] = up(ma, s) * 255
        return rgba, s
    fg, s_fg = place(432, 264)
    Image.fromarray(fg).save(f"{OUT}/icon_foreground_432.png")
    mono = fg.copy(); mono[..., :3] = 255
    Image.fromarray(mono).save(f"{OUT}/icon_mono_432.png")
    ref, s_ref = place(512, 512 * 66 / 108)
    flat = np.zeros((512, 512, 3), np.uint8); flat[:] = pal_bg
    flat[ref[..., 3] > 0] = ref[ref[..., 3] > 0][:, :3]
    save(flat, "icon_512.png")
    REPORT["icon"] = dict(cell=(round(c, 2), round(c, 2)), grid=rgb.shape[:2][::-1], mark=(w, h), scale_fg=s_fg,
                          scale_ref=s_ref, bg=hexc(pal_bg), ncol=len(pal), edge_align=round(fr, 2))


# ---------- shelf ----------
def do_shelf():
    im = load(f"{SRC}/empty_shelf_source.png")
    H, W, _ = im.shape
    frac = lambda a: is_mag(a).mean(-1)
    t = 0; b = H; l = 0; r = W
    while frac(im[t]) > .5: t += 1
    while frac(im[b - 1]) > .5: b -= 1
    while frac(im[:, l]) > .5: l += 1
    while frac(im[:, r - 1]) > .5: r -= 1
    # eat the blurred fringe: keep trimming while any edge pixel is still magenta-tinted
    while is_mag(im[t, l:r]).any() or is_mag(im[b - 1, l:r]).any() or is_mag(im[t:b, l]).any() or is_mag(im[t:b, r - 1]).any():
        t, l, b, r = t + 1, l + 1, b - 1, r - 1
    t, l, b, r = t + 2, l + 2, b - 2, r - 2
    crop = im[t:b, l:r]
    c, px, py, fr = measure(crop, 7, 11)
    px, py, _ = fit_phases(crop, c)
    cells = sample(crop, c, px, py)
    pal = ward(cells, 16)
    rgb = pal[to_idx(cells, pal)].astype(np.uint8)
    save(rgb, "empty_shelf.png")
    REPORT["shelf"] = dict(cell=(round(c, 2), round(c, 2)), grid=rgb.shape[:2][::-1], crop=(l, t, r, b), ncol=len(pal),
                           edge_align=round(fr, 2))


# ---------- candle ----------
def do_candle():
    im = load(f"{SRC}/candle_source.png")
    nm = ~is_mag_loose(im)
    cols = np.where(nm.sum(0) > 3)[0]
    runs = np.split(cols, np.where(np.diff(cols) > 40)[0] + 1)
    assert len(runs) == 4, len(runs)
    first = runs[0]
    rows = np.where(nm[:, first[0]:first[-1] + 1].sum(1) > 3)[0]
    c, px, py, fr = measure(im[max(0, rows[0] - 40):rows[-1] + 40, first[0] - 40:first[-1] + 40], 11.5, 13.5)
    sprites = []
    for r_ in runs:
        x0, x1 = max(0, r_[0] - 40), min(im.shape[1], r_[-1] + 40)
        rr = np.where(nm[:, r_[0]:r_[-1] + 1].sum(1) > 3)[0]
        y0, y1 = max(0, rr[0] - 40), min(im.shape[0], rr[-1] + 40)
        sub = im[y0:y1, x0:x1]
        ax_, ay_, _ = fit_phases(sub, c)
        cells = sample(sub, c, ax_, ay_)
        sprites.append(cells)
    alls = [s.reshape(-1, 3) for s in sprites]
    allc = np.concatenate(alls)
    keep = ~is_mag_loose(allc) & ~is_mag(allc) & ~tinted(allc)
    pal = ward(allc[keep], 10)
    S_ = []
    for cells in sprites:
        idx = to_idx(cells, pal)
        tr = is_mag_loose(cells) | is_mag(cells)
        tint = tinted(cells) & ~tr           # tinted cell: fringe if it touches background, else remap to nearest clean colour
        padt = np.pad(tr, 1, constant_values=True)
        touch = padt[:-2, 1:-1] | padt[2:, 1:-1] | padt[1:-1, :-2] | padt[1:-1, 2:]
        idx[tr | (tint & touch)] = -1
        ys, xs = np.where(idx >= 0)
        S_.append(idx[ys.min():ys.max() + 1, xs.min():xs.max() + 1])
    # flame = warm & bright palette colours; wick = warm & dark
    pr, pg, pb = pal[:, 0], pal[:, 1], pal[:, 2]
    warm = pr > pb + 25
    luma = 0.3 * pr + 0.59 * pg + 0.11 * pb
    flame_set = set(np.where(warm & (luma > 140))[0]); wick_set = set(np.where(warm & (luma <= 140))[0])
    info = []
    for s in S_:
        fl = np.isin(s, list(flame_set)); wk = np.isin(s, list(wick_set))
        wy, wx = np.where(wk)
        info.append(dict(flame=fl, wick=wk, wtop=wy.min(), wcol=int(round(np.median(wx)))))
    REPORT["candle_dbg"] = dict(pal=[hexc(p) for p in pal], flame=sorted(flame_set), wick=sorted(wick_set),
                                sizes=[s.shape for s in S_], wtop=[i['wtop'] for i in info], wcol=[i['wcol'] for i in info])
    # one clean body: candle 0 with flame cells removed
    b0 = S_[0].copy(); b0[info[0]['flame']] = -1
    wt0, wc0 = info[0]['wtop'], info[0]['wcol']
    body = b0[wt0:]                     # wax + wick + drips, from wick top down
    bh, bw = body.shape
    wtop_b, wcol_b = 0, wc0
    # (wick top is row 0 of body, so flame cells sit at negative rows)
    flames = []
    for s, f in zip(S_, info):
        ys, xs = np.where(f['flame'])
        flames.append(((ys - f['wtop']), (xs - f['wcol']), s[f['flame']]))
    top = min(fy.min() for fy, _, _ in flames)           # most negative row
    left = min(min(0, fx.min() + wcol_b) for _, fx, _ in flames)
    right = max(max(bw, fx.max() + wcol_b + 1) for _, fx, _ in flames)
    CW, CH = right - left, bh - top
    frames = []
    for fy, fx, fv in flames:
        cv = -np.ones((CH, CW), int)
        cv[fy - top, fx + wcol_b - left] = fv
        by0 = -top
        sub = cv[by0:by0 + bh, -left:-left + bw]
        sub[body >= 0] = body[body >= 0]          # body (and wick) always wins -> identical in every frame
        frames.append(cv)
    rgbas = []
    for i, cv in enumerate(frames):
        rgba = np.zeros(cv.shape + (4,), np.uint8)
        m = cv >= 0
        rgba[m, :3] = pal[cv[m]]; rgba[m, 3] = 255
        Image.fromarray(rgba).save(f"{OUT}/candle_{i}.png")
        rgbas.append(rgba)
    Image.fromarray(np.concatenate(rgbas, 1)).save(f"{OUT}/candle_sheet.png")
    s = 6
    gif = []
    for rgba in rgbas:
        bgimg = np.zeros(rgba.shape[:2] + (3,), np.uint8); bgimg[:] = BG_GIF
        m = rgba[..., 3] > 0; bgimg[m] = rgba[m, :3]
        gif.append(Image.fromarray(up(bgimg, s)).convert("P", palette=Image.ADAPTIVE, colors=32))
    gif[0].save(f"{OUT}/candle_flicker_preview.gif", save_all=True, append_images=gif[1:], duration=170, loop=0, disposal=1)
    REPORT["candle"] = dict(cell=(round(c, 2), round(c, 2)), canvas=(CW, CH), body=(bw, bh), ncol=len(pal), edge_align=round(fr, 2))


def tinted(a):
    """pink/magenta-tinted colours: hue 295..20 deg (magenta..salmon) with real saturation (lavender wax is < 295)."""
    a = np.asarray(a).astype(float) / 255
    mx, mn = a.max(-1), a.min(-1); d = mx - mn + 1e-9
    r, g, b = a[..., 0], a[..., 1], a[..., 2]
    h = np.where(mx == r, ((g - b) / d) % 6, np.where(mx == g, (b - r) / d + 2, (r - g) / d + 4)) * 60
    return ((h >= 295) | (h < 20)) & (d / (mx + 1e-9) >= .25)


def is_mag_loose(a):
    a = np.asarray(a).astype(int)
    return (np.minimum(a[..., 0], a[..., 2]) - a[..., 1] >= 50) & (abs(a[..., 0] - a[..., 2]) <= 60) & (np.minimum(a[..., 0], a[..., 2]) > 150)


# ---------- review sheet ----------
def review():
    font = ImageFont.load_default(size=18)
    def pil(n): return Image.open(f"{OUT}/{n}").convert("RGBA")
    def on(rgba, bg):
        b = Image.new("RGBA", rgba.size, bg + (255,)); b.alpha_composite(rgba); return b.convert("RGB")
    def nn(img, s): return img.resize((img.width * s, img.height * s), Image.NEAREST)
    def src(n, size): return Image.open(f"{SRC}/{n}").convert("RGB").resize(size, Image.LANCZOS)  # view-only reduction
    rows = []
    ic = pil("icon_native.png"); icp = nn(ic, 6)
    rows.append(("icon: source (left, downscaled for viewing) vs icon_native x6", src("icon_source.png", icp.size), icp.convert("RGB")))
    f512 = pil("icon_512.png")
    fg = pil("icon_foreground_432.png"); mono = pil("icon_mono_432.png")
    # launcher circle preview: circle diameter = 72/108 of the 432 canvas
    pv = on(fg, BG_LAUNCHER)
    mask = Image.new("L", pv.size, 0); d = 432 * 72 // 108
    ImageDraw.Draw(mask).ellipse(((432 - d) // 2, (432 - d) // 2, (432 + d) // 2 - 1, (432 + d) // 2 - 1), fill=255)
    grey = Image.new("RGB", pv.size, (90, 90, 90)); grey.paste(pv, mask=mask)
    ImageDraw.Draw(grey).rectangle((84, 84, 347, 347), outline=(255, 80, 80))  # 264 safe zone
    rows.append(("icon_512 | foreground_432 on #1E1733 in circle mask (red = 264 safe box) | mono_432", f512.convert("RGB"), grey, on(mono, (60, 60, 60))))
    sh = pil("empty_shelf.png"); shp = nn(sh, 4)
    rows.append(("empty_shelf: source (with magenta border) vs processed x4", src("empty_shelf_source.png", shp.size), shp.convert("RGB")))
    sheet = pil("candle_sheet.png"); sp = nn(sheet, 6)
    rows.append(("candle: source vs candle_sheet x6 (on #3A2C5E)", src("candle_source.png", (sp.width, int(768 * sp.width / 2046))), on(sp, BG_GIF)))
    W = max(sum(i.width for i in r[1:]) + 20 * len(r) for r in rows)
    H = sum(max(i.height for i in r[1:]) + 50 for r in rows)
    out = Image.new("RGB", (W, H), (30, 30, 30)); dr = ImageDraw.Draw(out); y = 0
    for r in rows:
        dr.text((10, y + 8), r[0], fill=(255, 255, 255), font=font); y += 36; x = 10
        for im_ in r[1:]:
            out.paste(im_, (x, y)); x += im_.width + 20
        y += max(i.height for i in r[1:]) + 14
    out.crop((0, 0, W, y)).save(f"{OUT}/review.png")


# ---------- self-check ----------
def check():
    names = [f for f in os.listdir(OUT) if f.endswith(".png") and f != "review.png"]
    limits = {"icon_native.png": 8, "icon_512.png": 8, "empty_shelf.png": 16}
    for n in names:
        a = np.asarray(Image.open(f"{OUT}/{n}").convert("RGBA"))
        vis = a[a[..., 3] > 0][:, :3]
        assert not is_mag(vis).any() and not is_mag_loose(vis).any(), f"magenta-ish pixels in {n}"
        if n.startswith("candle_"): assert not tinted(vis).any(), f"pink-tinted pixels in {n}"
        if n.startswith(("candle_", "icon_foreground", "icon_mono")):
            assert set(np.unique(a[..., 3])) <= {0, 255}, f"alpha not binary in {n}"
        if n in limits: assert len(np.unique(vis, axis=0)) <= limits[n], f"too many colours in {n}"
    fr = [Image.open(f"{OUT}/candle_{i}.png") for i in range(4)]
    assert len({f.size for f in fr}) == 1, "frame sizes differ"
    sheet = np.asarray(Image.open(f"{OUT}/candle_sheet.png").convert("RGBA"))
    assert sheet.shape[1] == 4 * fr[0].width
    assert len(np.unique(sheet[sheet[..., 3] > 0][:, :3], axis=0)) <= 10, "candle colour limit"
    a = [np.asarray(f.convert("RGBA")) for f in fr]
    bh = REPORT["candle"]["body"][1]
    for i in (1, 2, 3):  # body + wick identical in all frames (everything from wick top down)
        assert (a[i][-bh:] == a[0][-bh:]).all(), f"body differs in frame {i}"
    g = Image.open(f"{OUT}/candle_flicker_preview.gif"); assert g.n_frames == 4
    fgm = np.asarray(Image.open(f"{OUT}/icon_foreground_432.png"))[..., 3] > 0
    ys, xs = np.where(fgm)
    assert ys.min() >= 84 and ys.max() < 348 and xs.min() >= 84 and xs.max() < 348, "foreground outside safe zone"
    print("SELF-CHECK PASSED")


if __name__ == "__main__":
    os.makedirs(SRC, exist_ok=True); os.makedirs(OUT, exist_ok=True)
    for n, p in INPUTS.items(): shutil.copyfile(os.path.expandvars(p), f"{SRC}/{n}")
    do_icon(); do_shelf(); do_candle(); review()
    for k, v in REPORT.items(): print(k, v)
    check()
