"""Generates launcher icons and a 320x180 Android TV banner as PNG (no dependencies)."""
import os, struct, zlib, math

BG = (14, 22, 32, 255)
ACCENT = (30, 136, 229, 255)
WHITE = (242, 245, 248, 255)
DIM = (120, 144, 170, 255)


class Img:
    def __init__(self, w, h):
        self.w, self.h = w, h
        self.px = [[(0, 0, 0, 0)] * w for _ in range(h)]

    def blend(self, x, y, c):
        if 0 <= x < self.w and 0 <= y < self.h:
            a = c[3] / 255.0
            d = self.px[y][x]
            self.px[y][x] = (
                int(c[0] * a + d[0] * (1 - a)),
                int(c[1] * a + d[1] * (1 - a)),
                int(c[2] * a + d[2] * (1 - a)),
                max(d[3], c[3]),
            )

    def rect(self, x0, y0, x1, y1, c):
        for y in range(int(y0), int(y1)):
            for x in range(int(x0), int(x1)):
                self.blend(x, y, c)

    def rrect(self, x0, y0, x1, y1, r, c):
        for y in range(int(y0), int(y1)):
            for x in range(int(x0), int(x1)):
                dx = min(max(x0 + r - x, 0), max(x - (x1 - r - 1), 0))
                dy = min(max(y0 + r - y, 0), max(y - (y1 - r - 1), 0))
                if dx * dx + dy * dy <= r * r:
                    self.blend(x, y, c)

    def tri(self, p0, p1, p2, c):
        xs = [p0[0], p1[0], p2[0]]
        ys = [p0[1], p1[1], p2[1]]
        for y in range(int(min(ys)), int(max(ys)) + 1):
            for x in range(int(min(xs)), int(max(xs)) + 1):
                def sign(a, b, p):
                    return (p[0] - b[0]) * (a[1] - b[1]) - (a[0] - b[0]) * (p[1] - b[1])
                d1 = sign(p0, p1, (x, y))
                d2 = sign(p1, p2, (x, y))
                d3 = sign(p2, p0, (x, y))
                neg = d1 < 0 or d2 < 0 or d3 < 0
                pos = d1 > 0 or d2 > 0 or d3 > 0
                if not (neg and pos):
                    self.blend(x, y, c)

    def save(self, path):
        raw = b"".join(
            b"\x00" + b"".join(struct.pack("4B", *p) for p in row) for row in self.px
        )

        def chunk(tag, data):
            return (
                struct.pack(">I", len(data))
                + tag
                + data
                + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
            )

        png = b"\x89PNG\r\n\x1a\n"
        png += chunk(b"IHDR", struct.pack(">IIBBBBB", self.w, self.h, 8, 6, 0, 0, 0))
        png += chunk(b"IDAT", zlib.compress(raw, 9))
        png += chunk(b"IEND", b"")
        with open(path, "wb") as f:
            f.write(png)


def make_icon(size, path):
    img = Img(size, size)
    s = size / 48.0
    img.rrect(0, 0, size, size, int(10 * s), BG)
    img.rrect(int(4 * s), int(13 * s), int(17 * s), int(17 * s), int(2 * s), ACCENT)
    img.rrect(int(4 * s), int(21 * s), int(20 * s), int(25 * s), int(2 * s), DIM)
    img.rrect(int(4 * s), int(29 * s), int(15 * s), int(33 * s), int(2 * s), DIM)
    cx, cy, r = 31 * s, 27 * s, int(13 * s)
    img.rrect(int(cx - r), int(cy - r), int(cx + r), int(cy + r), int(r * 0.35), (255, 255, 255, 30))
    img.tri((cx - 4.5 * s, cy - 6.5 * s), (cx - 4.5 * s, cy + 6.5 * s), (cx + 7 * s, cy), WHITE)
    img.save(path)


def make_banner(w, h, path):
    img = Img(w, h)
    img.rect(0, 0, w, h, BG)
    # subtle left band
    img.rect(0, 0, 8, h, ACCENT)
    for i, (yy, ww) in enumerate(((58, 78), (86, 62), (114, 92))):
        img.rrect(46, yy, 46 + ww, yy + 12, 6, DIM if i else ACCENT)
    cx, cy, r = 240, 90, 46
    img.rrect(cx - r, cy - r, cx + r, cy + r, 16, (255, 255, 255, 18))
    img.tri((cx - 16, cy - 26), (cx - 16, cy + 26), (cx + 26, cy), WHITE)
    # small signal bars
    for i, hh in enumerate((14, 22, 30, 38)):
        img.rect(300 + i * 10, 130 - hh, 306 + i * 10, 130, ACCENT)
    img.save(path)


root = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "app", "src", "main", "res")
for density, size in (
    ("mipmap-mdpi", 48),
    ("mipmap-hdpi", 72),
    ("mipmap-xhdpi", 96),
    ("mipmap-xxhdpi", 144),
    ("mipmap-xxxhdpi", 192),
):
    d = os.path.join(root, density)
    os.makedirs(d, exist_ok=True)
    make_icon(size, os.path.join(d, "ic_launcher.png"))
os.makedirs(os.path.join(root, "drawable-nodpi"), exist_ok=True)
make_banner(320, 180, os.path.join(root, "drawable-nodpi", "tv_banner.png"))
print("icons done")
