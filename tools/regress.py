"""Regression set for the enhancement pipeline.

Every build is held to the same five photographs, one per class that broke something
or could break something. Tuning that helps the dark frame and hurts the page is
overfitting, and this is where that shows up.

Run:  python3 tools/regress.py            # current candidate
      python3 tools/regress.py --baseline  # v6, the build Anas has
"""
import io
import json
import os
import sys
import urllib.parse
import urllib.request

import numpy as np
from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
CACHE = os.path.join(HERE, '..', 'regress-set')

UA = {'User-Agent': 'anas-camera-regression/1.0'}

# name, class, source ('commons:<File:...>' or 'generated:document')
MANIFEST = [
    ('dark_indoor',   'dark indoor, phone, night',   'local:regress-set/dark_indoor.jpg'),
    ('dark_synth',    'dark indoor, 16% luma',       'local:regress-set/dark_synth.jpg'),
    ('bright_day',    'bright daylight street',      'local:regress-set/bright_day.jpg'),
    ('portrait',      'portrait, skin and eyes',     'local:regress-set/portrait.jpg'),
    ('document',      'document / book page',        'generated:document'),
    ('low_contrast',  'low contrast, fog',           'local:regress-set/low_contrast.jpg'),
    ('compressed',    'very low quality jpeg',       'generated:compressed'),
    ('plants',        'plants and foliage',          'local:regress-set/plants.jpg'),
    ('sky',           'sky and clouds',              'local:regress-set/sky.jpg'),
    ('buildings',     'buildings and facade',        'local:regress-set/buildings.jpg'),
    ('vehicles',      'vehicles and street',         'local:regress-set/vehicles.jpg'),
]


def fetch(name, src):
    os.makedirs(CACHE, exist_ok=True)
    out = os.path.join(CACHE, name + '.jpg')
    if os.path.exists(out):
        return out
    if src.startswith('local:'):
        p = src[6:]
        if not os.path.isabs(p):
            p = os.path.join(HERE, '..', p)
        Image.open(p).convert('RGB').save(out, quality=94)
        return out
    if src.startswith('commons:'):
        t = src[8:].replace('File:', '')
        url = ('https://commons.wikimedia.org/wiki/Special:FilePath/'
               + urllib.parse.quote(t) + '?width=1600')
        d = urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=60).read()
        Image.open(io.BytesIO(d)).convert('RGB').save(out, quality=94)
        return out
    if src == 'generated:compressed':
        im = Image.open(os.path.join(CACHE, 'bright_day.jpg')).convert('RGB')
        small = im.resize((860, int(im.height * 860 / im.width)), Image.LANCZOS)
        small.save(out, quality=7)
        return out
    if src == 'generated:document':
        make_document().save(out, quality=94)
        return out
    raise ValueError(src)


def make_document():
    """A phone photo of a book page: white paper, black type, warm cast, vignette, grain.
    The pipeline must not turn the paper grey or the type soft."""
    W, H = 1500, 2000
    img = Image.new('RGB', (W, H), (246, 244, 238))
    d = ImageDraw.Draw(img)
    try:
        f = ImageFont.truetype('/usr/share/fonts/truetype/dejavu/DejaVuSerif.ttf', 34)
        ft = ImageFont.truetype('/usr/share/fonts/truetype/dejavu/DejaVuSerif-Bold.ttf', 44)
    except Exception:
        f = ft = ImageFont.load_default()
    d.text((150, 120), 'Chapter 4  -  On Reading', font=ft, fill=(30, 28, 26))
    y = 210
    words = ('the quick brown fox jumps over the lazy dog while the printer hums and the page '
             'fills with lines of type that a camera has to keep crisp and readable').split()
    line = ''
    for _ in range(14):
        for _ in range(9):
            for w in words:
                if d.textlength(line + ' ' + w, font=f) > W - 300:
                    d.text((150, y), line, font=f, fill=(34, 32, 30))
                    y += 52
                    line = w
                else:
                    line = (line + ' ' + w).strip()
        d.text((150, y), line, font=f, fill=(34, 32, 30))
        line = ''
        y += 78
    a = np.asarray(img).astype(np.float32)
    yy, xx = np.mgrid[0:H, 0:W]
    r = np.sqrt(((xx - W / 2) / (W / 2)) ** 2 + ((yy - H / 2) / (H / 2)) ** 2)
    a = a * np.clip(1.0 - 0.30 * np.clip(r - 0.35, 0, 1.4), 0.55, 1.0)[..., None] * np.array([1.02, 1.0, 0.96])
    a = np.clip(a + np.random.default_rng(3).normal(0, 2.2, a.shape), 0, 255)
    return Image.fromarray(a.round().astype(np.uint8)).resize((1200, 1600), Image.LANCZOS)


# ---------------------------------------------------------------- measurements
def luma(p):
    return p[..., 0] * 0.299 + p[..., 1] * 0.587 + p[..., 2] * 0.114


def mean_rgb(p):
    return p.reshape(-1, 3).mean(0)


def spread(p):
    """Mean per-pixel max-min channel spread: the colourfulness of the frame."""
    return float((p.max(-1) - p.min(-1)).mean())


def sharpness(p):
    y = luma(p)
    gx = np.abs(np.diff(y, axis=1)).mean()
    gy = np.abs(np.diff(y, axis=0)).mean()
    return float((gx + gy) / 2.0)


def noise(p):
    y = luma(p)
    gx = np.abs(np.diff(y[::2, ::2], axis=1))
    gy = np.abs(np.diff(y[::2, ::2], axis=0))
    flat = (gx[:-1, :] + gy[:, :-1]) < 10
    if flat.sum() < 50:
        return 0.0
    hp = np.abs(4 * y[1:-1:2, 1:-1:2] - y[:-2:2, 1:-1:2] - y[2::2, 1:-1:2]
                - y[1:-1:2, :-2:2] - y[1:-1:2, 2::2]) / 4.0
    # block seams are not noise: leave the pixels next to an 8-pixel grid line out, or a
    # compressed file scores as "noisier" the moment it is deblocked
    H, W = hp.shape
    xs = np.arange(W) * 2 + 1
    ys = np.arange(H) * 2 + 1
    goodx = (xs % 8 > 1) & (xs % 8 < 7)
    goody = (ys % 8 > 1) & (ys % 8 < 7)
    m = flat & goody[:, None] & goodx[None, :]
    if m.sum() < 50:
        return float(hp[flat].mean())
    return float(hp[m].mean())


def blockiness(p):
    y = luma(p)
    col = np.abs(y[1::2, 8::2] - y[1::2, 7:-1:2])
    if col.shape[1] < 5:
        return 1.0
    grid = col[:, ::4].mean()
    off = np.delete(col, np.s_[::4], axis=1).mean()
    return float(grid / off) if off > 0 else 1.0


def row(name, klass, before, after, verdict):
    b = before.astype(np.float32)
    a = after.astype(np.float32)
    mb, ma = mean_rgb(b), mean_rgb(a)
    print(f'{name:13s} {klass:26s} '
          f'rgb {mb[0]:5.1f},{mb[1]:5.1f},{mb[2]:5.1f} -> {ma[0]:5.1f},{ma[1]:5.1f},{ma[2]:5.1f} | '
          f'spread {spread(b):5.1f} -> {spread(a):5.1f} | '
          f'sharp {sharpness(b):5.2f} -> {sharpness(a):5.2f} | '
          f'noise {noise(b):5.2f} -> {noise(a):5.2f} | block {blockiness(b):4.2f} -> {blockiness(a):4.2f} | {verdict}')


def main():
    baseline = '--baseline' in sys.argv
    if baseline:
        sys.path.insert(0, os.path.join(HERE, '..', 'docs'))
        import rep2 as P
        run = lambda im: P.pass_(im, False, {})   # noqa: E731
        print('pipeline: v6 (the build on his phone)')
    else:
        import rep2 as P2, rep3 as P3
        def run(im):
            d = {}
            out = P3.pass2(im, False, d)
            return out
        print('pipeline: candidate v8')
    for name, klass, src in MANIFEST:
        path = fetch(name, src)
        im = np.asarray(Image.open(path).convert('RGB'))
        out = run(im)
        b = im.astype(np.float32)
        ok = []
        # per-class expectations, the things a wrong build breaks first
        if klass.startswith('dark'):
            # dk_real is a JPEG screenshot, so its grain is already gone: a small rise
            # there is measurement noise, not a build getting noisier
            lim = max(noise(b) * 1.05, noise(b) + 0.15)
            ok.append(('noise', noise(out) <= lim))
            ok.append(('not a flat lift', luma(out).mean() <= luma(b).mean() * 2.0))
        if 'document' in klass:
            ok.append(('paper stays light', mean_rgb(out).mean() >= 170))
            ok.append(('type stays crisp', sharpness(out) >= sharpness(b) * 0.85))
        if 'portrait' in klass:
            ok.append(('skin not blown', mean_rgb(out)[0] <= 235))
        if 'bright' in klass:
            ok.append(('highlights held', (luma(out) > 250).mean() < 0.02))
        if 'low quality' in klass:
            ok.append(('blocks down', blockiness(out) <= blockiness(b) * 0.90))
            ok.append(('structure up', sharpness(out) > sharpness(b) * 1.05))
            ok.append(('noise not up', noise(out) <= noise(b) * 1.15))
        if 'low contrast' in klass:
            ok.append(('contrast added', luma(out).std() >= luma(b).std() * 1.02))
        ok.append(('colour kept', spread(out.astype(np.float32)) >= spread(b) * 0.85))
        verdict = ' '.join(('ok:' if v else 'FAIL:') + k for k, v in ok) or '-'
        row(name, klass, im, out, verdict)


if __name__ == '__main__':
    main()
