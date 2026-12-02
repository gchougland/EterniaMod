"""Build the roof signs from the same character names and icons as the Hub map."""
import json
import re
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[2]
RES = ROOT / "src/main/resources"
TEXTURES = RES / "Common/Particles/Eternia/HubSigns"
EFFECTS = RES / "Server/Particles/Eternia/HubSigns"
TEXTURES.mkdir(parents=True, exist_ok=True)
EFFECTS.mkdir(parents=True, exist_ok=True)
identity = (ROOT / "src/main/java/com/hexvane/eterniamod/setup/HubNpcIdentity.java").read_text()
font = str(ROOT / "website/web/fonts/SourceSans3.ttf")

for role, name, job in re.findall(r'\w+\("(Eternia_\w+)","([^"]+)","([^"]+)"', identity):
    key = role + "_BuildingSign"
    plaque = Image.new("RGBA", (256, 64))
    draw = ImageDraw.Draw(plaque)
    draw.rounded_rectangle((1, 1, 254, 62), radius=7, fill="#152b2e", outline="#d8b66b", width=2)
    icon = Image.open(RES / f"Common/UI/WorldMap/MapMarkers/{role}.png").convert("RGBA")
    icon.thumbnail((44, 44), Image.Resampling.LANCZOS)
    plaque.alpha_composite(icon, (8, 10))
    for text, y, size, color in [(job, 18, 21, "#ebc879"), (name, 44, 20, "#fff5dc")]:
        while size > 0:
            face = ImageFont.truetype(font, size)
            face.set_variation_by_name("SemiBold" if y == 18 else "Medium")
            if draw.textlength(text, font=face) <= 193:
                break
            size -= 1
        draw.text((56, y), text, anchor="lm", font=face, fill=color)
    plaque.save(TEXTURES / f"{key}.png")
    # Hytale measures the billboard in texture pixels at 32 pixels per block.
    fixed = lambda value: {"Min": value, "Max": value}
    spawner = {
        "Shape": "Cube", "RenderMode": "BlendLinear", "ParticleRotationInfluence": "Billboard",
        "LinearFiltering": True, "LightInfluence": 0, "MaxConcurrentParticles": 1,
        "TotalParticles": fixed(1), "ParticleLifeSpan": fixed(2.5), "SpawnRate": fixed(20),
        "Particle": {"Texture": f"Particles/Eternia/HubSigns/{key}.png", "SoftParticles": "Disable",
                     "ScaleRatioConstraint": "None", "InitialAnimationFrame": {
                         "Scale": {"X": fixed(0.65), "Y": fixed(0.65)}, "Opacity": 1, "Color": "#ffffff"}}
    }
    system = {"Spawners": [{"SpawnerId": key}], "LifeSpan": 2.6, "CullDistance": 64, "BoundingRadius": 4}
    for ext, data in [("particlesystem", system), ("particlespawner", spawner)]:
        (EFFECTS / f"{key}.{ext}").write_text(json.dumps(data, indent=2) + "\n")
