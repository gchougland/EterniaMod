"""Draws the Hub tutorial's direction arrow in the Citadel style, at 24 headings.

Flat faceted shapes in the theme colours, like the Stats icons: a brass chevron with a light and a shaded
facet, a thin ivory rim, a deep teal outline and a small ivory spark. Each heading is drawn from rotated
points (not a rotated picture), so edges stay crisp, nothing is clipped and the shadow always falls the
same way. Frame k points k * 15 degrees clockwise from straight up.

    python tools/art/tutorial_arrow.py
"""
import math
from pathlib import Path

from PIL import Image, ImageDraw

OUT = Path(__file__).resolve().parents[2] / "src/main/resources/Common/UI/Custom/EterniaMod/Tutorial"
SIZE = 128
SS = 4  # supersampling for smooth edges
STEPS = 24
C = SIZE / 2

TEAL = (35, 60, 62, 255)        # #233c3e outline
SHADOW = (12, 20, 22, 110)
RIM = (240, 232, 213, 255)      # #f0e8d5 ivory
BRASS_LIGHT = (238, 211, 150, 255)
BRASS = (216, 182, 107, 255)    # #d8b66b
BRASS_DARK = (170, 134, 70, 255)

# The chevron pointing up, centred on the middle of the frame (its tip and tail fit inside a radius of 52).
TIP, RIGHT, NOTCH, LEFT = (0, -50), (38, 42), (0, 22), (-38, 42)
RIDGE = [(0, -50), (4, 16), (0, 22), (-4, 16)]
SPARK = [(0, -36), (5, -25), (0, -15), (-5, -25)]


def grow(points, factor):
    cx = sum(x for x, _ in points) / len(points)
    cy = sum(y for _, y in points) / len(points)
    return [(cx + (x - cx) * factor, cy + (y - cy) * factor) for x, y in points]


def place(points, degrees, dx=0.0, dy=0.0):
    a = math.radians(degrees)
    cos, sin = math.cos(a), math.sin(a)
    return [((C + x * cos - y * sin + dx) * SS, (C + x * sin + y * cos + dy) * SS) for x, y in points]


def frame(degrees: float) -> Image.Image:
    big = Image.new("RGBA", (SIZE * SS, SIZE * SS), (0, 0, 0, 0))
    d = ImageDraw.Draw(big)
    chevron = [TIP, RIGHT, NOTCH, LEFT]
    d.polygon(place(grow(chevron, 1.16), degrees, 3, 4), fill=SHADOW)
    d.polygon(place(grow(chevron, 1.16), degrees), fill=TEAL)
    d.polygon(place(grow(chevron, 1.07), degrees), fill=RIM)
    d.polygon(place([TIP, NOTCH, LEFT], degrees), fill=BRASS_LIGHT)
    d.polygon(place([TIP, RIGHT, NOTCH], degrees), fill=BRASS_DARK)
    d.polygon(place(RIDGE, degrees), fill=BRASS)
    d.polygon(place(SPARK, degrees), fill=RIM)
    # The HUD draws the arrow at 56 units. Keep a two-pixel sample per unit.
    return big.resize((112, 112), Image.Resampling.LANCZOS)


def main() -> None:
    OUT.mkdir(parents=True, exist_ok=True)
    for k in range(STEPS):
        frame(k * 360 / STEPS).save(OUT / f"Arrow{k:02d}.png")
    print(f"Wrote {STEPS} arrows to {OUT}")


if __name__ == "__main__":
    main()
