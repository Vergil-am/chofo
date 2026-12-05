# Draws the pixel شوفو, "Chofo" and keyhole. Run from this folder: python3 make_pixel.py .  (needs rsvg-convert)
# Pixel wordmarks for Chofo: شوفو and "Chofo" drawn on a grid, plus a pixel keyhole, as SVG.
import os, subprocess, sys
OUT = sys.argv[1]
os.makedirs(OUT, exist_ok=True)

def arabic():
    px = set()
    def waw(x0):  # final waw: loop on the baseline (row 6), tail down to the left
        for x, y in [(2,3),(3,3),(1,4),(4,4),(1,5),(4,5),(2,6),(3,6),(4,6),(3,7),(0,8),(1,8),(2,8)]:
            px.add((x0 + x, y))
    def line(x_from, x_to):
        for x in range(x_from, x_to + 1): px.add((x, 6))
    def feh(x0):  # initial feh: loop on the baseline, one dot above
        for x, y in [(1,4),(2,4),(0,5),(3,5),(0,6),(1,6),(2,6),(3,6),(1,2)]:
            px.add((x0 + x, y))
    def sheen(x0):  # initial sheen: three teeth, three dots above
        line(x0, x0 + 6)
        for t in (2, 4, 6): px.update({(x0 + t, 4), (x0 + t, 5)})
        px.update({(x0 + 4, 0), (x0 + 3, 1), (x0 + 5, 1)})
    # Drawn left to right on the page, so: waw+feh, then waw+sheen.
    waw(0); line(5, 6); feh(7)
    waw(13); line(18, 19); sheen(18)
    return px

LATIN = {
    'C': ['.###.', '#...#', '#....', '#....', '#....', '#...#', '.###.'],
    'h': ['#....', '#....', '#.##.', '##..#', '#...#', '#...#', '#...#'],
    'o': ['.....', '.....', '.###.', '#...#', '#...#', '#...#', '.###.'],
    'f': ['..##', '.#..', '###.', '.#..', '.#..', '.#..', '.#..'],
}
def latin(word):
    px, x = set(), 0
    for ch in word:
        rows = LATIN[ch]
        for y, row in enumerate(rows):
            for i, c in enumerate(row):
                if c == '#': px.add((x + i, y))
        x += len(rows[0]) + 1
    return px

def size(px):
    return max(x for x, _ in px) + 1, max(y for _, y in px) + 1

def rects(px, cell, ox, oy, fill):
    return ''.join(f'<rect x="{ox + x * cell}" y="{oy + y * cell}" width="{cell}" height="{cell}" fill="{fill}"/>' for x, y in sorted(px))

GRAD = '<linearGradient id="g" gradientUnits="userSpaceOnUse" x1="0" y1="0" x2="{w}" y2="{h}"><stop offset="0" stop-color="#cba6f7"/><stop offset="1" stop-color="#f5c2e7"/></linearGradient>'

def keyhole_pixels(n=24):
    """The keyhole logo on an n×n grid, from its shapes (branding/chofo-icon.svg, 512 space): each
    cell takes the colour of the shape at its centre."""
    import math
    cells = {}
    unit = 512 / n
    for gy in range(n):
        for gx in range(n):
            x, y = (gx + 0.5) * unit, (gy + 0.5) * unit
            # The tile: a square with rounded corners (radius 112).
            cx, cy = min(max(x, 112), 400), min(max(y, 112), 400)
            if (x - cx) ** 2 + (y - cy) ** 2 > 112 ** 2: continue
            kind = 'tile'
            # The keyhole: a circle and a widening stem.
            in_circle = (x - 256) ** 2 + (y - 190) ** 2 <= 100 ** 2
            in_stem = 276 <= y <= 422 and abs(x - 256) <= 50 + (y - 276) / (422 - 276) * 34
            if in_circle or in_stem: kind = 'dark'
            # The eye: an almond 156 wide, 64 tall; the iris, and the play button in it.
            if abs(x - 256) < 78 and abs(y - 190) < 32 * (1 - ((x - 256) / 78) ** 2):
                kind = 'eye'
                if (x - 256) ** 2 + (y - 190) ** 2 <= 38 ** 2: kind = 'tile'
                if 246 <= x <= 274 and abs(y - 190) <= 18 * (274 - x) / 28: kind = 'dark'
            cells[(gx, gy)] = kind
    # The eye is only a few cells tall here, so it's drawn by hand: white, the iris, and a play
    # arrow pointing right. Centred on the keyhole's circle.
    eye = [
        '...WIIW...',
        '.WWIPIIWW.',
        'WWIIPPIIWW',
        '.WWIPIIWW.',
        '...WIIW...',
    ]
    if n == 24:
        for dy, row in enumerate(eye):
            for dx, c in enumerate(row):
                x, y = 7 + dx, 7 + dy
                if c == '.': cells[(x, y)] = 'dark'
                else: cells[(x, y)] = {'W': 'eye', 'I': 'tile', 'P': 'dark'}[c]
    return cells

def keyhole_svg_body(cells, cell, ox, oy):
    colour = {'tile': 'url(#g)', 'dark': '#11111b', 'eye': '#cdd6f4'}
    return ''.join(f'<rect x="{ox + x * cell}" y="{oy + y * cell}" width="{cell}" height="{cell}" fill="{colour[k]}"/>' for (x, y), k in sorted(cells.items()))

def save(name, w, h, body, bg=True):
    svg = (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {w} {h}" width="{w}" height="{h}" shape-rendering="crispEdges">'
           f'<title>Chofo</title><defs>{GRAD.format(w=w, h=h)}</defs>'
           + (f'<rect width="{w}" height="{h}" fill="#1e1e2e"/>' if bg else '') + body + '</svg>\n')
    open(f'{OUT}/{name}.svg', 'w').write(svg)
    subprocess.run(['rsvg-convert', f'{OUT}/{name}.svg', '-o', f'{OUT}/{name}.png'], check=True)

C = 24  # one pixel of the design, in SVG units
ar, la = arabic(), latin('Chofo')
(aw, ah), (lw, lh) = size(ar), size(la)
pad = 2 * C

save('shofo-pixel', aw * C + 2 * pad, ah * C + 2 * pad, rects(ar, C, pad, pad, 'url(#g)'))
save('chofo-pixel', lw * C + 2 * pad, lh * C + 2 * pad, rects(la, C, pad, pad, 'url(#g)'))
key = keyhole_pixels(24)
save('keyhole-pixel', 24 * C, 24 * C, keyhole_svg_body(key, C, 0, 0), bg=False)

# Lockup: pixel keyhole, then شوفو over Chofo, centred.
kc = 14  # keyhole cell size in the lockup
kw = 24 * kc
text_w = max(aw, lw) * C
gap = 3 * C
w = pad + kw + gap + text_w + pad
text_h = ah * C + C * 2 + lh * C
h = max(kw, text_h) + 2 * pad
ky = (h - kw) // 2
ty = (h - text_h) // 2
body = keyhole_svg_body(key, kc, pad, ky)
tx = pad + kw + gap
body += rects(ar, C, tx + (text_w - aw * C) // 2, ty, 'url(#g)')
body += rects(la, C, tx + (text_w - lw * C) // 2, ty + ah * C + 2 * C, 'url(#g)')
save('chofo-pixel-lockup', w, h, body)
print('ok', aw, ah, lw, lh)
