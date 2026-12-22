"""Generate the hexagon voucher pictograms (Icons/voucher*.svg and native PNG renditions).

Same flat brass, sage, ivory and deep green shapes as generate-stats-icons.py, drawn at 4x and scaled down.
"""
import math
from pathlib import Path
from PIL import Image, ImageDraw

OUT = Path(__file__).resolve().parents[1] / 'src/main/resources/Common/UI/Custom/EterniaMod/Icons'
BRASS, SAGE, IVORY, GREEN = '#d8b66b', '#85c5b3', '#f0e8d5', '#233c3e'
HEXAGON = [([(64, 6), (116, 35), (116, 93), (64, 122), (12, 93), (12, 35)], BRASS),
           ([(64, 16), (107, 40), (107, 88), (64, 112), (21, 88), (21, 40)], GREEN)]


def icon(name, parts):
    image = Image.new('RGBA', (512, 512)); draw = ImageDraw.Draw(image)
    svg = ['<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 128 128">']
    for points, fill in HEXAGON + parts:
        draw.polygon([(x * 4, y * 4) for x, y in points], fill=fill)
        svg.append('<polygon points="' + ' '.join(f'{x},{y}' for x, y in points) + f'" fill="{fill}"/>')
    (OUT / (name + '.svg')).write_text('\n'.join(svg + ['</svg>']) + '\n', encoding='utf-8')
    image.resize((128, 128), Image.Resampling.LANCZOS).save(OUT / (name + '.png'))


def around(radius, angle):
    return round(64 + radius * math.cos(angle), 1), round(64 + radius * math.sin(angle), 1)


icon('voucherHouse', [
    ([(43, 62), (64, 44), (85, 62), (85, 90), (43, 90)], SAGE),
    ([(31, 62), (64, 32), (97, 62), (91, 69), (64, 45), (37, 69)], BRASS),
    ([(57, 70), (71, 70), (71, 90), (57, 90)], GREEN),
])
# A gear: production.
icon('voucherProduction', [
    ([around(r, math.pi / 4 * tooth + off) for tooth in range(8) for off, r in ((-.24, 23), (-.17, 33), (.17, 33), (.24, 23))], SAGE),
    ([around(10, math.pi / 8 * i) for i in range(16)], IVORY),
])
