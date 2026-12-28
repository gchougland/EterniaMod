"""Pictures for the teleporter screen: land behind the cards, unmapped ground on its map, the saved star and the player mark.

The land is cut from the made up map in notes/pictures/portal-mockup/source/art. It ships in Common/EterniaMod, which
AssetImage loads one picture at a time, so it takes no room in the shared interface atlas.

    python scripts/generate-teleporter-art.py
"""
import math
from pathlib import Path
from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[1]
SOURCE = ROOT / 'notes/pictures/portal-mockup/source/art'
LAND = ROOT / 'src/main/resources/Common/EterniaMod/Teleporters'
UI = ROOT / 'src/main/resources/Common/UI/Custom/EterniaMod/Teleporters'
# Centres on the half size map. Names are PortalLand's.
PLACES = {'plains': (760, 330), 'forest': (980, 250), 'desert': (520, 60), 'autumn': (790, 400),
          'snow': (290, 560), 'mountain': (720, 170), 'coast': (560, 300), 'river': (640, 250)}
SIZES = {'': (448, 184), 'Big': (464, 278)}
MAP_SIZE = (1312, 752)  # PortalMapArea


def small(image, path, colours=128):
    image.convert('RGB').quantize(colours, method=Image.MEDIANCUT, dither=Image.Dither.NONE).save(path, optimize=True)


def star(fill, line):
    m = Image.new('RGBA', (160, 160)); d = ImageDraw.Draw(m)
    p = [(80 + r * math.sin(i * math.pi / 5), 86 - r * math.cos(i * math.pi / 5)) for i in range(10) for r in [72 if i % 2 == 0 else 31]]
    d.polygon(p, fill=fill); d.line(p + p[:2], fill=line, width=13, joint='curve')
    return m.resize((40, 40), Image.LANCZOS)


LAND.mkdir(parents=True, exist_ok=True); UI.mkdir(parents=True, exist_ok=True)
land = Image.open(SOURCE / 'map.png').convert('RGB')
for name, (cx, cy) in PLACES.items():
    for suffix, (w, h) in SIZES.items():
        x, y = min(max(cx * 2, w // 2), land.width - w // 2), min(max(cy * 2, h // 2), land.height - h // 2)
        small(land.crop((x - w // 2, y - h // 2, x - w // 2 + w, y - h // 2 + h)), LAND / f'{name}{suffix}.png')
blank = Image.new('RGB', MAP_SIZE, '#1b2a2b'); d = ImageDraw.Draw(blank)
for x in range(-MAP_SIZE[1], MAP_SIZE[0], 24): d.line([(x, MAP_SIZE[1]), (x + MAP_SIZE[1], 0)], fill='#22353a', width=6)
small(blank, LAND / 'Unmapped.png', 8)
star('#d8b66b', '#d8b66b').save(UI / 'Star.png'); star(None, '#b5c3b8').save(UI / 'StarOff.png')
Image.open(SOURCE / 'Player.png').convert('RGBA').save(UI / 'You.png')
