#!/usr/bin/env python3
"""Generates the mod icon: a gold trophy on a red/blue split advancement frame.

Drawn as 32x32 pixel art, saved upscaled (nearest neighbour):
  src/main/resources/assets/advancement_rivals/icon.png  (128x128, fabric.mod.json)
  docs/icon/icon-512.png                                 (512x512, Modrinth)
  src/main/resources/web/favicon.png                     (64x64, web UI tab icon)
"""
from pathlib import Path
from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
N = 32

OUTLINE = (20, 20, 20, 255)
GOLD_LIGHT = (255, 241, 160, 255)
GOLD = (232, 176, 32, 255)
GOLD_DARK = (160, 106, 16, 255)
RED = (224, 64, 64, 255)
RED_DARK = (170, 40, 40, 255)
BLUE = (60, 140, 255, 255)
BLUE_DARK = (36, 92, 190, 255)
SHADOW = (0, 0, 0, 110)

TROPHY = [
    "..KKKKKKKKKK..",
    "KKKWHYYYYYOKKK",
    "KYKHYYYYYYOKYK",
    "KYKHYYYYYYOKYK",
    "KYKHYYYYYOOKYK",
    ".KYKYYYYYOKYK.",
    "..KKYYYYYOKK..",
    "...KKYYYOKK...",
    "....KKYOKK....",
    ".....KYOK.....",
    ".....KYOK.....",
    "....KYYYOK....",
    "...KHYYYYOK...",
    "...KKKKKKKK...",
]
TROPHY_COLORS = {"K": OUTLINE, "Y": (255, 204, 51, 255), "H": GOLD_LIGHT,
                 "W": (255, 255, 255, 255), "O": (200, 138, 18, 255)}

FRAME_LO, FRAME_HI = 2, 29   # outer frame bounds (inclusive)
INNER_LO, INNER_HI = 6, 25   # coloured inner area (inclusive)
CUT = 3                      # corner cut of the outer frame


def inside_frame(x, y):
    if not (FRAME_LO <= x <= FRAME_HI and FRAME_LO <= y <= FRAME_HI):
        return False
    dx = min(x - FRAME_LO, FRAME_HI - x)
    dy = min(y - FRAME_LO, FRAME_HI - y)
    return dx + dy >= CUT


def on_frame_edge(x, y):
    return inside_frame(x, y) and not all(
        inside_frame(x + a, y + b) for a, b in ((1, 0), (-1, 0), (0, 1), (0, -1)))


def draw():
    img = Image.new("RGBA", (N, N), (0, 0, 0, 0))
    px = img.load()

    # Gold frame with bevel (light top-left, dark bottom-right).
    for y in range(N):
        for x in range(N):
            if not inside_frame(x, y):
                continue
            if on_frame_edge(x, y):
                px[x, y] = OUTLINE
            elif x + y < N - 1 and (x <= FRAME_LO + 1 or y <= FRAME_LO + 1):
                px[x, y] = GOLD_LIGHT
            elif x >= FRAME_HI - 1 or y >= FRAME_HI - 1:
                px[x, y] = GOLD_DARK
            else:
                px[x, y] = GOLD

    # Inner area split diagonally: red team top-left, blue team bottom-right.
    for y in range(INNER_LO - 1, INNER_HI + 2):
        for x in range(INNER_LO - 1, INNER_HI + 2):
            if x in (INNER_LO - 1, INNER_HI + 1) or y in (INNER_LO - 1, INNER_HI + 1):
                px[x, y] = OUTLINE
                continue
            d = x + y - (INNER_LO + INNER_HI)
            if d < 0:
                px[x, y] = RED_DARK if (x == INNER_LO or y == INNER_LO) else RED
            elif d == 0:
                px[x, y] = (255, 255, 255, 255)
            else:
                px[x, y] = BLUE_DARK if (x == INNER_HI or y == INNER_HI) else BLUE

    # Trophy with a soft drop shadow.
    h, w = len(TROPHY), len(TROPHY[0])
    ox, oy = (N - w) // 2, (N - h) // 2
    shadow = Image.new("RGBA", (N, N), (0, 0, 0, 0))
    for ty, row in enumerate(TROPHY):
        for tx, c in enumerate(row):
            if c != ".":
                shadow.putpixel((ox + tx + 1, oy + ty + 1), SHADOW)
    img = Image.alpha_composite(img, shadow)
    px = img.load()
    for ty, row in enumerate(TROPHY):
        for tx, c in enumerate(row):
            if c != ".":
                px[ox + tx, oy + ty] = TROPHY_COLORS[c]
    return img


def main():
    img = draw()
    out = ROOT / "src/main/resources/assets/advancement_rivals/icon.png"
    out.parent.mkdir(parents=True, exist_ok=True)
    img.resize((128, 128), Image.NEAREST).save(out)
    img.resize((512, 512), Image.NEAREST).save(ROOT / "docs/icon/icon-512.png")
    img.resize((64, 64), Image.NEAREST).save(ROOT / "src/main/resources/web/favicon.png")
    print("wrote", out)


if __name__ == "__main__":
    main()
