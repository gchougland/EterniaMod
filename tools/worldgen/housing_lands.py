"""Builds the Eternia housing lands: a World Gen V1 (Server/WorldGen) world for housing.

Rolling plains for hexagon claims, crossed by rivers, with mountain ranges and seas. No caves, no structures, no trees on the plains.

Every biome shares one height formula (Eternia_Housing_Height on one straight curve), so borders never step. The
biomes only decide the ground, plants, environment and map colour. Hexagons may be claimed only where the
environment is Env_Eternia_Housing_Plains (HousingBiomes.java).

Run:  python -I tools/worldgen/housing_lands.py
Vanilla layers are copied from the installed pre-release Assets.zip (HYTALE_ASSETS overrides the path).
"""
import json, os, struct, sys, zlib, zipfile

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), '..', '..'))
RES = os.path.join(ROOT, 'src', 'main', 'resources')
ASSETS = os.environ.get('HYTALE_ASSETS',
    os.path.expandvars(r'%APPDATA%/Hytale/install/pre-release/package/game/latest/Assets.zip'))

WORLD = 'Eternia_Housing_Lands'
ZONE = 'Eternia_Housing_Lands'
PLAINS, PEAKS, SHORE, SEA, RIVER = ('Eternia_Housing_Plains', 'Eternia_Housing_Peaks', 'Eternia_Housing_Shore',
                                   'Eternia_Housing_Sea', 'Eternia_Housing_River')
T_PLAINS, C_PEAKS, C_SHORE, C_SEA, C_RIVER = ('Tile_' + PLAINS, 'Custom_' + PEAKS, 'Custom_' + SHORE, 'Custom_' + SEA,
                                             'Custom_' + RIVER)
ENV_PLAINS, ENV_PEAKS, ENV_COAST, ENV_RIVER = ('Env_Eternia_Housing_Plains', 'Env_Eternia_Housing_Peaks',
                                              'Env_Eternia_Housing_Coast', 'Env_Eternia_Housing_River')
MASK_COLOR = '#5fa83a'

# ---- The landform. Ground height h = TOP - SPAN * n, where n is Eternia_Housing_Height.
BOTTOM, TOP = 40, 260
SPAN = TOP - BOTTOM
SEA_LEVEL = 114
PLAINS_HEIGHT = 120          # middle of the plains roll
ROLL_BLOCKS = 7              # plains rise and fall this much in total, over a few hundred blocks
SEA_FLOOR = 74               # deepest sea floor
PEAK_RISE = 0.78             # share of the plains height above BOTTOM that the highest peaks add
SEA_START = 0.60             # raw sea noise where the shore begins (higher = less sea)
SEA_RAMP = 0.12              # raw sea noise from the shore to the deepest water
RANGE_START = 0.57           # raw range noise where foothills begin (higher = fewer mountains)
RANGE_RAMP = 0.17
PEAK_MIN = 0.03              # mountain biome begins where the rise passes this (about 4 blocks)
SEA_SCALE = 0.0011           # seas and coasts: higher = smaller, more frequent
RANGE_SCALE = 0.0012         # mountain ranges: higher = smaller, more frequent
RIVER_SCALE = 0.0010         # river courses
RIVER_LINE = (0.978, 0.998)   # raw ridge value where a river's banks start and where its deepest water is
RIVER_DEPTH = 11             # blocks a river cuts below the meadow at its middle
SHORE_END = 0.32             # sea depth where the beach gives way to the sea biome (squared depth: gentle beaches)
RIVER_BANK = 0.2             # river value where the river biome (and its no-claim band) begins

C = ROLL_BLOCKS / SPAN
A = (TOP - PLAINS_HEIGHT) / SPAN - C / 2
B = (TOP - SEA_FLOOR) / SPAN - A - C / 2
D = RIVER_DEPTH / SPAN


def simplex(seed, scale, octaves=2, persistence=0.4, **kw):
    d = {'Type': 'SIMPLEX', 'Seed': seed, 'Octaves': octaves, 'Persistence': persistence, 'Scale': scale}
    d.update(kw)
    return d


def wrap(noise, **kw):
    """A one-element MIN applies Formula or Normalize to a noise after its own wrappers."""
    d = {'Type': 'MIN', 'Noise': [noise]}
    d.update(kw)
    return d


NOISES = {
    # Plains swell, already spread over 0..1.
    'Eternia_Housing_Roll': {'Type': 'SUM', 'Noise': [
        simplex('Eternia-Housing-Roll', 0.0035, 2, 0.4),
        simplex('Eternia-Housing-Roll-Detail', 0.012, 2, 0.35)], 'Factors': [0.8, 0.2], 'Normalize': [0.25, 0.75]},
    # Raw sea field: very slow, so seas are a kilometre or more across.
    'Eternia_Housing_Sea_Field': {'Type': 'OLD_SIMPLEX', 'Seed': 'Eternia-Housing-Sea', 'FractalMode': 'OLDSCHOOL',
                                  'Octaves': 3, 'Persistence': 0.45, 'Scale': SEA_SCALE},
    # 0 on land, rising through the shore to 1 over the deepest water.
    'Eternia_Housing_Sea_Depth': wrap('Eternia_Housing_Sea_Field', Normalize=[SEA_START, SEA_START + SEA_RAMP]),
    # Mountain rise 0..PEAK_RISE: slow ranges, squared so foothills start gently, with ridge lines inside,
    # and faded out before the coast so mountains never meet the sea.
    'Eternia_Housing_Peak_Rise': {'Type': 'SUM', 'Noise': [{'Type': 'MULTIPLY', 'Noise': [
        wrap({'Type': 'OLD_SIMPLEX', 'Seed': 'Eternia-Housing-Ranges', 'FractalMode': 'OLDSCHOOL', 'Octaves': 3,
              'Persistence': 0.45, 'Scale': RANGE_SCALE, 'Normalize': [RANGE_START, RANGE_START + RANGE_RAMP]},
             Formula='SQUARED'),
        # Inside a range: long sharp ridges with valleys between, plus small crags.
        {'Type': 'SUM', 'Noise': [
            {'Type': 'CONSTANT', 'Value': 1},
            wrap(simplex('Eternia-Housing-Ridges', 0.0022, 4, 0.5, Formula='INVERTED_RIDGED_FIX'), Formula='SQUARED'),
            simplex('Eternia-Housing-Crags', 0.009, 3, 0.5, Formula='INVERTED_RIDGED_FIX')],
         'Factors': [0.18, 0.67, 0.15]},
        wrap('Eternia_Housing_Sea_Field', Normalize=[SEA_START - 0.14, SEA_START - 0.03], Formula='INVERTED')]}],
        'Factors': [PEAK_RISE]},
    # Rivers: 0 away from a river, 1 along its middle. They wind through the meadows and fade out at the mountains.
    'Eternia_Housing_River': {'Type': 'MULTIPLY', 'Noise': [
        wrap({'Type': 'OLD_SIMPLEX', 'Seed': 'Eternia-Housing-Rivers', 'FractalMode': 'OLDSCHOOL', 'Octaves': 3,
              'Persistence': 0.5, 'Scale': RIVER_SCALE, 'Formula': 'INVERTED_RIDGED'}, Normalize=list(RIVER_LINE)),
        wrap('Eternia_Housing_Peak_Rise', Normalize=[0, 0.04], Formula='INVERTED')]},
    # The one height field every biome uses. High n is low ground. Sea depth is squared so beaches slope gently.
    'Eternia_Housing_Height': {'Type': 'SUM', 'Noise': [
        wrap('Eternia_Housing_Peak_Rise', Formula='INVERTED'),
        wrap('Eternia_Housing_Sea_Depth', Formula='SQUARED'),
        'Eternia_Housing_Roll',
        'Eternia_Housing_River'], 'Factors': [A, B, C, D]},
}

CURVE = {'Type': 'Basic', 'Positions': [BOTTOM, TOP], 'Values': [1, 0]}
WATER = [{'SeedIndex': 0, 'Fluid': 'Water_Source', 'Min': 0, 'Max': SEA_LEVEL}]


def tint(colors, seed, scale=0.06):
    return {'Default': {'Values': [{'SeedIndex': i, 'Color': c, 'Weight': w} for i, (c, w) in enumerate(colors)],
                        'Noise': {'Type': 'OLD_SIMPLEX', 'Seed': seed, 'FractalMode': 'OLDSCHOOL', 'Octaves': 3,
                                  'Persistence': 0.5, 'Scale': scale}}, 'Entries': []}


def env(name):
    return {'Default': {'Values': [{'SeedIndex': 0, 'Name': name}]}, 'Entries': []}


def biome(kind, seed_name, environment, color, tints, selector=None, extra=None):
    d = {'Type': kind, 'SeedName': seed_name, 'Zones': [{'Zone': ZONE}],
         'TerrainHeightThreshold': CURVE, 'HeightmapNoise': 'Eternia_Housing_Height',
         'Layers': {'Default': 'Rock_Stone'}, 'Tint': tints, 'Environment': env(environment),
         'Water': WATER, 'MapColor': color}
    if kind == 'Tile':
        d['Weight'] = 1
    if selector:
        d['CustomBiomeGenerator'] = selector
    if extra:
        d.update(extra)
    return d


GRASS_TINT = tint([('6fa23d', 45), ('7bab42', 35), ('5f9437', 20)], 'Eternia-Housing-Grass-Tint')
BIOMES = {
    T_PLAINS: biome('Tile', PLAINS, ENV_PLAINS, '#7fb04a', GRASS_TINT),
    C_PEAKS: biome('Custom', PEAKS, ENV_PEAKS, '#8d8f86',
                   tint([('6e9a4a', 50), ('628f4d', 50)], 'Eternia-Housing-Peaks-Tint'),
                   {'Noise': wrap('Eternia_Housing_Peak_Rise'), 'Threshold': [PEAK_MIN, 1],
                    'BiomeMask': [PLAINS], 'Priority': 4}),
    C_SHORE: biome('Custom', SHORE, ENV_COAST, '#d9cc95', GRASS_TINT,
                   {'Noise': wrap('Eternia_Housing_Sea_Depth'), 'Threshold': [0.005, SHORE_END],
                    'BiomeMask': [PLAINS], 'Priority': 2}),
    C_SEA: biome('Custom', SEA, ENV_COAST, '#2f7fc4', GRASS_TINT,
                 {'Noise': wrap('Eternia_Housing_Sea_Depth'), 'Threshold': [SHORE_END, 1],
                  'BiomeMask': [PLAINS], 'Priority': 3}),
    C_RIVER: biome('Custom', RIVER, ENV_RIVER, '#4a9ad4', GRASS_TINT,
                   {'Noise': wrap('Eternia_Housing_River'), 'Threshold': [RIVER_BANK, 1],
                    'BiomeMask': [PLAINS], 'Priority': 1}),
}

ZONES = {ZONE: {
    'SeedName': ZONE,
    'Worlds': [{'World': WORLD, 'Colors': [{'Color': MASK_COLOR}]}],
    'BiomeGenerator': {'GridGenerator': {'Seed': 'Eternia-Housing-Biomes', 'Scale': 0.004, 'Randomizer': {
        'Generators': [{'SeedIndex': 0, 'Noise': {'Type': 'OLD_SIMPLEX', 'Seed': 'Eternia-Housing-Grid-Warp',
                                                  'Octaves': 3, 'Persistence': 0.5, 'Scale': 0.005},
                        'Amplitude': 75}]}}},
}}

WORLDS = {WORLD: {
    'Width': 1, 'Height': 1, 'OffsetX': 0, 'OffsetY': 0, 'Randomizer': {'Generators': []},
    'Masks': [{'Weight': 1.0, 'Mask': {'Type': 'Image', 'Resource': 'WorldGen/MaskImages/%s.png' % WORLD}}],
    'ZonePattern': {'Scale': 0.0004, 'Jitter': 0.4, 'Randomizer': {'Generators': [{'SeedIndex': 0, 'Noise': {
        'Type': 'OLD_SIMPLEX', 'Octaves': 3, 'Persistence': 0.5, 'Scale': 0.008}, 'Amplitude': 200}]}},
}}


def entries(*blocks):
    return {'Entries': [dict(SeedIndex=i, **b) for i, b in enumerate(blocks)]}


def mask(seed, scale, lo, hi, octaves=2):
    return {'Noise': {'Type': 'OLD_SIMPLEX', 'Seed': seed, 'FractalMode': 'OLDSCHOOL', 'Octaves': octaves,
                      'Persistence': 0.5, 'Scale': scale}, 'Threshold': [lo, hi]}


def slope(lo, hi):
    """Steepness of the shared height field: 0 flat, rising with slope."""
    return {'Noise': wrap('Eternia_Housing_Height', Gradient={'Mode': 'MAGNITUDE', 'Distance': 2.0,
                                                               'Normalize': 0.018}), 'Threshold': [lo, hi]}


def fray(named, lo, hi, jitter=0.15):
    """A threshold on a named noise with a little fine noise mixed in, so the edge breaks up instead of a hard line."""
    return {'Noise': {'Type': 'SUM', 'Noise': [named, {'Type': 'OLD_SIMPLEX', 'Seed': 'Eternia-Housing-Fray-' + named,
            'Octaves': 2, 'Persistence': 0.5, 'Scale': 0.08}], 'Factors': [1, jitter]},
            'Threshold': [lo + jitter / 2, hi + jitter / 2]}


def members(*keys):
    return [{'Biome': k} for k in keys]


LAYERS = {
    # Top skin. Plains: full grass, a few soft deep grass drifts. Peaks: stone on steep faces, scree, grass below.
    'Dynamic/Eternia_Housing/Eternia_Housing_A_Plains_Skin': {'Type': 'Dynamic', 'Biomes': members(T_PLAINS), 'Entries': [
        {'SeedIndex': 0, 'Blocks': entries({'Block': 'Soil_Grass_Deep'}),
         'NoiseMask': mask('Eternia-Housing-Deep-Grass', 0.03, 0, 0.22)},
        {'SeedIndex': 1, 'Blocks': entries({'Block': 'Soil_Grass_Full'})}]},
    'Dynamic/Eternia_Housing/Eternia_Housing_A_Peaks_Skin': {'Type': 'Dynamic', 'Biomes': members(C_PEAKS), 'Entries': [
        {'SeedIndex': 0, 'Blocks': entries({'Block': 'Rock_Shale'}), 'NoiseMask': slope(0.55, 1)},
        {'SeedIndex': 1, 'Blocks': entries({'Block': 'Soil_Gravel'}, {'Block': 'Rock_Stone', 'Repeat': 2}),
         'NoiseMask': slope(0.38, 0.55)},
        {'SeedIndex': 2, 'Blocks': entries({'Block': 'Soil_Grass_Cold'}, {'Block': 'Soil_Dirt_Cold', 'Repeat': 3})}]},
    # The beach's inland edge frays: grass in tongues and islands, then sandy grass, then sand.
    'Dynamic/Eternia_Housing/Eternia_Housing_A_Shore_Skin': {'Type': 'Dynamic', 'Biomes': members(C_SHORE), 'Entries': [
        {'SeedIndex': 0, 'Blocks': entries({'Block': 'Soil_Grass_Full'}), 'NoiseMask': fray('Eternia_Housing_Sea_Depth', 0, 0.13)},
        {'SeedIndex': 1, 'Blocks': entries({'Block': 'Soil_Grass_Deep'}), 'NoiseMask': fray('Eternia_Housing_Sea_Depth', 0.13, 0.17)},
        {'SeedIndex': 2, 'Blocks': entries({'Block': 'Soil_Gravel_Sand_White'}),
         'NoiseMask': mask('Eternia-Housing-Shell-Sand', 0.06, 0.62, 1)},
        {'SeedIndex': 3, 'Blocks': entries({'Block': 'Soil_Sand', 'Repeat': 4})}]},
    # River banks are meadow; the bed under the water is sand and gravel.
    'Dynamic/Eternia_Housing/Eternia_Housing_A_River_Skin': {'Type': 'Dynamic', 'Biomes': members(C_RIVER), 'Entries': [
        {'SeedIndex': 0, 'Blocks': entries({'Block': 'Soil_Gravel', 'Repeat': 2}), 'NoiseMask': fray('Eternia_Housing_River', 0.7, 1, 0.3)},
        {'SeedIndex': 1, 'Blocks': entries({'Block': 'Soil_Sand', 'Repeat': 3}), 'NoiseMask': fray('Eternia_Housing_River', 0.5, 1)},
        {'SeedIndex': 2, 'Blocks': entries({'Block': 'Soil_Grass_Full'})}]},
    'Dynamic/Eternia_Housing/Eternia_Housing_A_Sea_Skin': {'Type': 'Dynamic', 'Biomes': members(C_SEA), 'Entries': [
        {'SeedIndex': 0, 'Blocks': entries({'Block': 'Soil_Gravel', 'Repeat': 2}),
         'NoiseMask': mask('Eternia-Housing-Sea-Gravel', 0.04, 0, 0.3)},
        {'SeedIndex': 1, 'Blocks': entries({'Block': 'Soil_Sand', 'Repeat': 3})}]},
    'Dynamic/Eternia_Housing/Eternia_Housing_B_Plains_Soil': {'Type': 'Dynamic', 'Biomes': members(T_PLAINS, C_SHORE, C_RIVER), 'Entries': [
        {'SeedIndex': 0, 'Blocks': entries({'Block': 'Soil_Dirt', 'Repeat': [3, 5], 'RepeatNoise': {
            'Type': 'OLD_SIMPLEX', 'Seed': 'Eternia-Housing-Dirt', 'Octaves': 2, 'Persistence': 0.5, 'Scale': 0.05}})}]},
}

# Vanilla strata and bedrock, copied under our biomes. Peaks get the banded basalt and shale of the snow mountains.
VANILLA_LAYERS = {
    'Static/Shared/Rock/Stone_And_Basalt_Strata_Below_114.json': [T_PLAINS, C_SHORE, C_SEA, C_RIVER],
    'Static/Shared/Rock/Basalt_And_Stone_Strata_Below_255.json': [C_PEAKS],
    'Static/Shared/Rock/Bedrock_Below_5.json': [T_PLAINS, C_PEAKS, C_SHORE, C_SEA, C_RIVER],
}

ABOVE_SEA = {'Type': 'Basic', 'Positions': [SEA_LEVEL, SEA_LEVEL + 1], 'Values': [0, 1]}
GRASS_MASK = 'Match_Grass_Soils_And_Pathway_With_Full'


def cover(biome_key, blocks, density, parent, noise_mask=None, height=ABOVE_SEA, on_water=False):
    row = {'Biome': biome_key, 'Blocks': [dict(SeedIndex=i, **b) for i, b in enumerate(blocks)],
           'Density': density, 'Parent': parent}
    if noise_mask:
        row['NoiseMask'] = noise_mask
    if height:
        row['HeightThreshold'] = height
    if on_water:
        row['OnWater'] = True
    return row


def drift(seed, lo, hi, scale=0.012):
    """Wide soft drifts for meadows: flowers gather in patches tens of blocks across."""
    return {'Noise': {'Type': 'SUM', 'Noise': [
        {'Type': 'OLD_SIMPLEX', 'Seed': seed, 'FractalMode': 'OLDSCHOOL', 'Octaves': 2, 'Persistence': 0.4, 'Scale': scale},
        {'Type': 'OLD_SIMPLEX', 'Seed': seed + '-Edge', 'Octaves': 2, 'Persistence': 0.4, 'Scale': 0.09}],
        'Factors': [0.85, 0.15]}, 'Threshold': [lo, hi]}


BELOW = lambda y: {'Type': 'Basic', 'Positions': [y - 2, y], 'Values': [1, 0]}
BETWEEN = lambda a, b: {'Type': 'Basic', 'Positions': [a, a + 2, b - 2, b], 'Values': [0, 1, 1, 0]}
SNOW_LINE = 204

COVERS = {
    'Eternia_Housing/Eternia_Housing_Plains_Grass': {'Biomes': [
        cover(T_PLAINS, [{'Block': 'Plant_Grass_Lush_Short', 'Weight': 0.5}, {'Block': 'Plant_Grass_Sharp_Short', 'Weight': 0.3},
                         {'Block': 'Plant_Grass_Sharp', 'Weight': 0.2}], 0.42, GRASS_MASK)]
        + [cover(k, [{'Block': 'Plant_Grass_Lush_Short', 'Weight': 0.5}, {'Block': 'Plant_Grass_Sharp_Short', 'Weight': 0.5}],
                 0.3, GRASS_MASK) for k in (C_SHORE, C_RIVER)]},
    'Eternia_Housing/Eternia_Housing_River_Reeds': {'Biomes': [
        cover(C_RIVER, [{'Block': 'Plant_Reeds_Wet', 'Weight': 0.6}, {'Block': 'Plant_Grass_Sharp_Tall', 'Weight': 0.4}],
              0.4, GRASS_MASK, mask('Eternia-Housing-Reeds', 0.05, 0.4, 1), BETWEEN(SEA_LEVEL, SEA_LEVEL + 4))]},
    'Eternia_Housing/Eternia_Housing_Plains_Tall_Grass': {'Biomes': [
        cover(T_PLAINS, [{'Block': 'Plant_Grass_Sharp_Wild', 'Weight': 0.7}, {'Block': 'Plant_Grass_Sharp_Tall', 'Weight': 0.3}],
              0.35, GRASS_MASK, drift('Eternia-Housing-Tall-Grass', 0.62, 1, 0.02))]},
    'Eternia_Housing/Eternia_Housing_Meadow_Warm': {'Biomes': [
        cover(T_PLAINS, [{'Block': 'Plant_Flower_Common_Yellow2', 'Weight': 0.45}, {'Block': 'Plant_Flower_Common_Red2', 'Weight': 0.35},
                         {'Block': 'Plant_Flower_Common_White2', 'Weight': 0.2}], 0.34, GRASS_MASK,
              drift('Eternia-Housing-Meadow-Warm', 0.58, 1))]},
    'Eternia_Housing/Eternia_Housing_Meadow_Cool': {'Biomes': [
        cover(T_PLAINS, [{'Block': 'Plant_Flower_Flax_Blue', 'Weight': 0.6}, {'Block': 'Plant_Flower_Common_Violet', 'Weight': 0.25},
                         {'Block': 'Plant_Flower_Common_White2', 'Weight': 0.15}], 0.32, GRASS_MASK,
              drift('Eternia-Housing-Meadow-Cool', 0.6, 1))]},
    'Eternia_Housing/Eternia_Housing_Shore_Grass': {'Biomes': [
        cover(C_SHORE, [{'Block': 'Plant_Grass_Sharp_Wild', 'Weight': 0.6}, {'Block': 'Plant_Grass_Sharp_Short', 'Weight': 0.4}],
              0.12, 'Match_Soil_Sand', mask('Eternia-Housing-Dune-Grass', 0.05, 0.55, 1), BETWEEN(SEA_LEVEL + 2, 140))]},
    'Eternia_Housing/Eternia_Housing_Sea_Weed': {'Biomes': [
        cover(C_SEA, [{'Block': 'Plant_Seaweed_Grass', 'Weight': 0.7}, {'Block': 'Plant_Seaweed_Grass_Tall', 'Weight': 0.3}],
              0.18, 'Match_Soil_Sand', mask('Eternia-Housing-Seaweed', 0.03, 0.5, 1), BELOW(SEA_LEVEL - 3)),
        cover(C_RIVER, [{'Block': 'Plant_Seaweed_Grass', 'Weight': 1}], 0.12, 'Match_Soil_Sand',
              mask('Eternia-Housing-River-Weed', 0.05, 0.45, 1), BELOW(SEA_LEVEL - 1))]},
    'Eternia_Housing/Eternia_Housing_Peaks_Grass': {'Biomes': [
        cover(C_PEAKS, [{'Block': 'Plant_Grass_Winter', 'Weight': 0.7}, {'Block': 'Plant_Grass_Winter_Tall', 'Weight': 0.3}],
              0.35, 'Match_Soil_Grass_Cold', None, BELOW(SNOW_LINE - 6))]},
    'Eternia_Housing/Eternia_Housing_Peaks_Flowers': {'Biomes': [
        cover(C_PEAKS, [{'Block': 'Plant_Flower_Common_Violet', 'Weight': 0.5}, {'Block': 'Plant_Flower_Common_White2', 'Weight': 0.5}],
              0.08, 'Match_Soil_Grass_Cold', drift('Eternia-Housing-Alpine-Flowers', 0.6, 1, 0.03), BELOW(170))]},
    'Eternia_Housing/Eternia_Housing_Peaks_Snow': {'Biomes': [
        cover(C_PEAKS, [{'Block': 'Soil_Snow', 'Weight': 1, 'Offset': -1}], 1, 'Match_Soil_Grass_Cold', None,
              {'Type': 'Basic', 'Positions': [SNOW_LINE - 4, SNOW_LINE + 2], 'Values': [0, 1]}),
        cover(C_PEAKS, [{'Block': 'Soil_Snow', 'Weight': 1, 'Offset': -1}], 1, 'Match_Soil_Gravel', None,
              {'Type': 'Basic', 'Positions': [SNOW_LINE, SNOW_LINE + 6], 'Values': [0, 1]})]},
    'Eternia_Housing/Eternia_Housing_Peaks_Scree': {'Biomes': [
        cover(C_PEAKS, [{'Block': 'Rubble_Shale', 'Weight': 0.6}, {'Block': 'Rubble_Stone', 'Weight': 0.4}],
              0.06, 'Match_Soil_Gravel', None, BELOW(SNOW_LINE))]},
}

# A few firs on the lower mountain slopes only. Never on the plains.
PATTERNS = {
    'Eternia_Housing/Eternia_Housing_Peaks_Firs': {
        'GridGenerator': {'Seed': 'Eternia-Housing-Firs', 'Scale': 0.11, 'Density': 0.55, 'Jitter': 0.8},
        'ParentBlocks': 'Match_Grass_Soils_And_Dirt_And_Pathway_With_Cold',
        'HeightThreshold': {'Type': 'Basic', 'Positions': [130, 136, 160, 172], 'Values': [0, 1, 1, 0]},
        'NoiseMask': mask('Eternia-Housing-Fir-Groves', 0.02, 0.45, 1, 3),
        'Mask': 'Replace_All_For_Leaves_And_Wood',
        'Biomes': [{'Biome': C_PEAKS, 'Prefabs': [
            {'SeedIndex': 0, 'Prefab': 'Trees.Fir.Stage_1.*', 'Weight': 0.2},
            {'SeedIndex': 1, 'Prefab': 'Trees.Fir.Stage_2.*', 'Weight': 0.35},
            {'SeedIndex': 2, 'Prefab': 'Trees.Fir.Stage_3.*', 'Weight': 0.45}]}]},
}

# ---- Sky and weather. Every environment rolls the same set, weighted by hour.
GOLD, CLEAR, MIST, FIREFLIES = ('Eternia_Housing_Golden', 'Eternia_Housing_Clear', 'Eternia_Housing_Sea_Mist',
                                'Eternia_Housing_Fireflies')
WEATHERS = {
    GOLD: {'Parent': 'Zone1_Sunny', 'Tags': {'Eternia': ['Housing']},
           'SunlightColors': [{'Hour': 5, 'Color': '#ffc58a'}, {'Hour': 8, 'Color': '#fff1d6'}, {'Hour': 12, 'Color': '#fffaf0'},
                              {'Hour': 16, 'Color': '#fff0d2'}, {'Hour': 19, 'Color': '#ffbe78'}],
           'FogColors': [{'Hour': 3, 'Color': '#0d1530'}, {'Hour': 5, 'Color': '#f2b98a'}, {'Hour': 8, 'Color': '#c9d8f2'},
                         {'Hour': 17, 'Color': '#d9d4c0'}, {'Hour': 19, 'Color': '#f0a878'}, {'Hour': 21, 'Color': '#0d1530'}],
           'FogDistance': [-128, 1024]},
    CLEAR: {'Parent': 'Zone1_Sunny', 'Tags': {'Eternia': ['Housing']}},
    MIST: {'Parent': 'Zone1_Foggy_Light', 'Tags': {'Eternia': ['Housing']}},
    FIREFLIES: {'Parent': 'Zone1_Sunny_Fireflies', 'Tags': {'Eternia': ['Housing']},
                'Particle': {'SystemId': 'Fireflies_GS', 'OvergroundOnly': True, 'Color': '#e8d36a'}},
}


def forecast(night, morning, day, evening):
    hours = {}
    for h in range(24):
        table = night if h < 5 or h >= 21 else morning if h < 9 else day if h < 17 else evening
        hours[str(h)] = [{'WeatherId': w, 'Weight': n} for w, n in table]
    return hours


PLAINS_SKY = forecast(night=[(FIREFLIES, 60), (CLEAR, 30), (MIST, 10)],
                      morning=[(GOLD, 50), (MIST, 25), (CLEAR, 25)],
                      day=[(CLEAR, 55), (GOLD, 40), (MIST, 5)],
                      evening=[(GOLD, 70), (CLEAR, 20), (FIREFLIES, 10)])
COAST_SKY = forecast(night=[(CLEAR, 60), (MIST, 40)], morning=[(MIST, 55), (GOLD, 30), (CLEAR, 15)],
                     day=[(CLEAR, 60), (GOLD, 30), (MIST, 10)], evening=[(GOLD, 70), (CLEAR, 20), (MIST, 10)])
ENVIRONMENTS = {
    ENV_PLAINS: {'Parent': 'Env_Zone1_Plains', 'Tags': {'Zone1': ['Plains'], 'Eternia': ['Housing', 'Plains']},
                 'WeatherForecasts': PLAINS_SKY},
    ENV_PEAKS: {'Parent': 'Env_Zone1_Mountains', 'Tags': {'Zone1': ['Mountains'], 'Eternia': ['Housing', 'Peaks']},
                'WeatherForecasts': forecast(night=[(CLEAR, 80), (MIST, 20)], morning=[(MIST, 40), (GOLD, 40), (CLEAR, 20)],
                                             day=[(CLEAR, 70), (GOLD, 30)], evening=[(GOLD, 75), (CLEAR, 25)])},
    ENV_RIVER: {'Parent': 'Env_Zone1_Plains', 'WaterTint': '#3a9fd0', 'Tags': {'Zone1': ['Plains'], 'Eternia': ['Housing', 'River']},
                'WeatherForecasts': PLAINS_SKY},
    ENV_COAST: {'Parent': 'Env_Zone1_Shores', 'WaterTint': '#2a8fc9', 'Tags': {'Zone1': ['Shores'], 'Eternia': ['Housing', 'Coast']},
                'WeatherForecasts': COAST_SKY},
}


def png_1x1(hex_color):
    r, g, b = (int(hex_color[i:i + 2], 16) for i in (1, 3, 5))
    def chunk(tag, data):
        return struct.pack('>I', len(data)) + tag + data + struct.pack('>I', zlib.crc32(tag + data) & 0xffffffff)
    return (b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', 1, 1, 8, 2, 0, 0, 0))
            + chunk(b'IDAT', zlib.compress(bytes([0, r, g, b]))) + chunk(b'IEND', b''))


written = []


def write(rel, data):
    path = os.path.join(RES, *rel.split('/'))
    os.makedirs(os.path.dirname(path), exist_ok=True)
    body = data if isinstance(data, bytes) else (json.dumps(data, indent=2) + '\n').encode('utf-8')
    with open(path, 'wb') as f:
        f.write(body)
    written.append(rel)


def strip_pins(rows):
    return [{k: v for k, v in r.items() if k not in ('Order', 'ConvertedPin', 'SeedIndex', 'MaskCacheKey')} for r in rows]


def main():
    for k, v in NOISES.items(): write('Server/WorldGen/Noises/Eternia_Housing/%s.json' % k, v)
    for k, v in BIOMES.items(): write('Server/WorldGen/Biomes/Eternia_Housing/%s.json' % k, v)
    for k, v in ZONES.items(): write('Server/WorldGen/Zones/Eternia_Housing/%s.json' % k, v)
    for k, v in WORLDS.items(): write('Server/WorldGen/Worlds/%s.json' % k, v)
    write('Server/WorldGen/MaskImages/%s.png' % WORLD, png_1x1(MASK_COLOR))
    for k, v in LAYERS.items(): write('Server/WorldGen/Layers/%s.json' % k, v)
    with zipfile.ZipFile(ASSETS) as z:
        for src, keys in VANILLA_LAYERS.items():
            d = json.loads(z.read('Server/WorldGen/Layers/' + src))
            d['Biomes'] = strip_pins([{'Biome': k} for k in keys])
            write('Server/WorldGen/Layers/Static/Eternia_Housing/Eternia_Housing_%s' % src.rsplit('/', 1)[1], d)
    for k, v in COVERS.items(): write('Server/WorldGen/Covers/%s.json' % k, v)
    for k, v in PATTERNS.items(): write('Server/WorldGen/PrefabPatterns/%s.json' % k, v)
    for k, v in WEATHERS.items(): write('Server/Weathers/Eternia_Housing/%s.json' % k, v)
    for k, v in ENVIRONMENTS.items(): write('Server/Environments/Eternia_Housing/%s.json' % k, v)
    print('wrote %d files; plains %d to %d, sea floor %d, highest peak about %d' % (
        len(written), round(TOP - SPAN * (A + C)), round(TOP - SPAN * A), SEA_FLOOR,
        round(TOP - SPAN * (A * (1 - PEAK_RISE)))))


if __name__ == '__main__':
    main()
