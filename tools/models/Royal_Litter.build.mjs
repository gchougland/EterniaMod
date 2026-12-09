// The Royal Litter mount: a palanquin on two poles, carried by four Eternia servants. One entity model.
//
//   node tools/models/Royal_Litter.build.mjs            write the model, its guide texture and its model asset
//   node tools/models/Royal_Litter.build.mjs --check    build in memory and run the checks only
//   node tools/models/Royal_Litter.build.mjs --builtin-bearers   the fallback: bearers built into the model
//
// By default the bearers are separate player characters wearing real cosmetics (collections/LitterBearers.java),
// standing on the four Bearer- nodes. Built-in bearers are kept only as a fallback.
//
// Brief and decisions: docs/models/Royal_Litter/ (BRIEF.md, LOG.md). The kit is tools/models/kit (hytale-model-design).
//
// Model space: Y up, front = +Z, the model's left is +X, 64 units = 1 block, origin on the ground under the seat.
// The rider is placed at the mount anchor (0, 1.6 blocks, 0) = y 102, which is the seat cushion's top: the vanilla
// mount pose drops the pelvis 45 units, so the rider's origin sits on the cushion, feet about 33 below it, thighs
// spread to about 35 either side and knees forward to about 39. The cabin is open in front and wide for that.
//
// Names for animation:
//   Litter                    the cabin, poles and roof: leave still (the bearers' hands hold the poles)
//   FL-, FR-, BL-, BR-        prefix of each bearer: front/back, left (+X) / right (-X). Under each prefix:
//     -Root                   whole bearer: bob it
//     -L-Thigh, -R-Thigh      hip hinge: turn about X to step (negative swings the leg forward)
//     -L-Calf, -R-Calf        knee: turn about X (positive bends the foot back)
//     -L-Foot, -R-Foot        ankle
//     -Head                   turn to look
//     -Free-Arm, -Free-Forearm   the arm away from the pole: swing it
//     -Pole-Arm, -Pole-Forearm, -Pole-Hand   the arm holding the pole: leave it, so the hand stays on the pole
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { Rig, hiddenFaces, checkRig, checkJoints, checkHidden, checkEntity, report, sizeOf, namesOf, poseClip, writePng, drawUvMap, paintRig, clearBoxTexels, ramp, lch, rng, valueNoise, sstep, KIT_VERSION } from './kit/index.mjs';

const NAME = 'Royal_Litter';
const BUILTIN_BEARERS = process.argv.includes('--builtin-bearers');
const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '../..');
const OUT = path.join(ROOT, 'src/main/resources');
const PREVIEW = path.join(ROOT, 'preview/royal_litter');
const CHECK_ONLY = process.argv.includes('--check');
const DIR = `NPC/Eternia/Mounts/${NAME}`;
const ASSET = `Eternia_Mount_${NAME}`;

const GROUPS = ['Cabin', 'Roof', 'Bearer'];
const MATERIALS = { default: '#9a9a9a', wood: '#8a5a32', cloth: '#2f6b3a', cushion: '#3f7d46', brass: '#c9a23a', tunic: '#2e6a3c', sash: '#e8e0c4', skin: '#d9a77c', trousers: '#6b4a2e', boots: '#4a3220', cap: '#28603a' };

// The two poles run along the cabin sides at shoulder height; each bearer carries one on the inner shoulder.
// Player bearers carry the poles on top of the upper arm (the vanilla player's arm top is y 88.7, its head 30 wide),
// so the poles sit at 92; the built-in fallback bearers are shorter and carry them at 85.
const POLE_X = 46, POLE_Y = BUILTIN_BEARERS ? 85 : 92, POLE_HALF = 112;
const BEARER_Z = 84; // front bearers at +84, back at -84
const BEARER_OFF = 16; // built-in bearer centre sits this far outward of its pole
const PLAYER_OFF = 19; // a player bearer's centre: its 30 wide head clears the pole

function buildModel() {
  const r = new Rig({ groups: GROUPS });
  r.bone('Litter', { at: [0, 0, 0] });
  const cabin = (name, from, to, mat, extra = {}) => r.box(name, { parent: 'Litter', from, to, uv: { group: 'Cabin', mat, ...extra } });
  const roof = (name, from, to, mat, extra = {}) => r.box(name, { parent: 'Litter', from, to, uv: { group: 'Roof', mat, ...extra } });

  cabin('Base', [-42, 56, -42], [42, 64, 42], 'wood');
  // The posts stand inside the base's edge, so each post's foot is covered and the roof is held up by them.
  for (const [sx, sz, tag] of [[1, 1, 'FL'], [-1, 1, 'FR'], [1, -1, 'BL'], [-1, -1, 'BR']])
    cabin(`Post-${tag}`, [sx * 37 - 4, 63, sz * 37 - 4], [sx * 37 + 4, 188, sz * 37 + 4], 'wood', { key: 'Post', paired: 'sides' });
  cabin('Seat', [-18, 63, -20], [18, 94, 12], 'wood');
  // Update 8 seats a rider on a named node of the mount's model. This is the old anchor (0, 1.6 blocks, 0).
  r.bone('Mount-Attachment', { parent: 'Litter', at: [0, 102, 0] });
  cabin('Cushion', [-20, 93, -22], [20, 102, 14], 'cushion');
  cabin('Backrest', [-20, 101, -34], [20, 140, -21], 'cushion');
  // The back wall stops just above the backrest, below the rider's eye (about y 159), so the third person camera
  // behind the rider looks over it instead of into it.
  cabin('Back-Wall', [-32, 63, -38], [32, 142, -33], 'wood');
  cabin('L-Rail', [35, 63, -32], [39, 76, 32], 'wood', { key: 'Rail', paired: true });
  cabin('R-Rail', [-39, 63, -32], [-35, 76, 32], 'wood', { key: 'Rail', paired: true });

  // Poles and the brackets that tie them to the front and back posts.
  for (const sx of [1, -1]) {
    const side = sx > 0 ? 'L' : 'R';
    cabin(`${side}-Pole`, [sx * POLE_X - 3, POLE_Y - 3, -POLE_HALF], [sx * POLE_X + 3, POLE_Y + 3, POLE_HALF], 'wood', { key: 'Pole', paired: 'sides' });
    for (const sz of [1, -1])
      cabin(`${side}-Bracket-${sz > 0 ? 'F' : 'B'}`, [Math.min(sx * 39, sx * 47), POLE_Y - 4, sz * 37 - 2], [Math.max(sx * 39, sx * 47), POLE_Y + 4, sz * 37 + 2], 'brass', { key: 'Bracket', paired: true });
  }

  // Curtains: planes hanging from the ceiling, tied back beside the posts so the rider shows.
  const curtain = { key: 'Curtain', group: 'Cabin', mat: 'cloth' };
  for (const sx of [1, -1]) {
    const side = sx > 0 ? 'L' : 'R';
    r.quad(`${side}-Curtain-Front`, { parent: 'Litter', at: [sx * 29, 188, 34], size: [6, 92], normal: '+Z', offset: [0, -46, 0], uv: { ...curtain, key: 'Curtain-Front' } });
    for (const sz of [1, -1])
      r.quad(`${side}-Curtain-Side-${sz > 0 ? 'F' : 'B'}`, { parent: 'Litter', at: [sx * 35, 188, sz * 27], size: [10, 92], normal: '+X', offset: [0, -46, 0], uv: curtain });
  }

  // The tiered roof.
  roof('Ceiling', [-46, 187, -46], [46, 195, 46], 'wood');
  roof('Roof-1', [-38, 194, -38], [38, 202, 38], 'wood');
  roof('Roof-2', [-30, 201, -30], [30, 209, 30], 'wood');
  roof('Roof-3', [-21, 208, -21], [21, 216, 21], 'wood');
  roof('Roof-4', [-12, 215, -12], [12, 222, 12], 'brass');
  roof('Finial', [-3, 221, -3], [3, 234, 3], 'brass', { paired: 'sides' });
  for (const [sx, sz, tag] of [[1, 1, 'FL'], [-1, 1, 'FR'], [1, -1, 'BL'], [-1, -1, 'BR']])
    roof(`Roof-Knob-${tag}`, [sx * 42 - 3, 194, sz * 42 - 3], [sx * 42 + 3, 202, sz * 42 + 3], 'brass', { key: 'Roof-Knob', paired: 'sides' });

  for (const [tag, sx, sz] of [['FL', 1, 1], ['FR', -1, 1], ['BL', 1, -1], ['BR', -1, -1]]) {
    // Where a player bearer stands (origin on the ground), facing +Z. LitterBearers.java uses the same numbers.
    r.bone(`Bearer-${tag}`, { parent: 'Litter', at: [sx * (POLE_X + PLAYER_OFF), 0, sz * BEARER_Z] });
    if (BUILTIN_BEARERS) bearer(r, tag, sx * (POLE_X + BEARER_OFF), sz * BEARER_Z, -sx);
  }
  return r;
}

/**
 * One servant, built in the vanilla player's proportions (pelvis at 51, shoulders at about 82, a big head), standing at
 * (cx, 0, cz) facing +Z. `inner` is the side the pole is on: -1 = the bearer's -X side. All four share UV islands.
 */
function bearer(r, P, cx, cz, inner) {
  const uv = (key, mat, paired = false) => ({ key: `Bearer-${key}`, group: 'Bearer', mat, paired });
  r.bone(`${P}-Root`, { parent: 'Litter', at: [cx, 0, cz] });
  r.box(`${P}-Pelvis`, { parent: `${P}-Root`, from: [cx - 13, 46, cz - 7], to: [cx + 13, 58, cz + 7], uv: uv('Pelvis', 'trousers', 'sides') });
  r.box(`${P}-Torso`, { parent: `${P}-Pelvis`, from: [cx - 14, 57, cz - 8], to: [cx + 14, 83, cz + 8], uv: uv('Torso', 'tunic', 'sides') });
  r.box(`${P}-Neck`, { parent: `${P}-Torso`, at: [cx, 82, cz], size: [12, 5, 12], offset: [0, 1.5, 0], uv: uv('Neck', 'skin', true) });
  r.box(`${P}-Head`, { parent: `${P}-Neck`, at: [cx, 83, cz], size: [24, 24, 24], offset: [0, 11, 0], uv: uv('Head', 'skin') });
  r.box(`${P}-Cap`, { parent: `${P}-Head`, at: [cx, 104, cz], size: [20, 6, 20], offset: [0, 2, -1], uv: uv('Cap', 'cap', 'sides') });

  // Legs: hip, knee and ankle hinges, each part run a unit into the next so a bent joint stays closed.
  for (const sx of [1, -1]) {
    const s = sx > 0 ? 'L' : 'R', x = cx + sx * 7;
    r.box(`${P}-${s}-Thigh`, { parent: `${P}-Pelvis`, at: [x, 49, cz], size: [10, 22, 12], offset: [0, -10, 0], uv: uv('Thigh', 'trousers') });
    r.box(`${P}-${s}-Calf`, { parent: `${P}-${s}-Thigh`, at: [x, 28, cz], size: [10, 23, 12], offset: [0, -10.5, 0], stretch: [0.94, 1, 0.94], joins: [`${P}-${s}-Thigh`], uv: uv('Calf', 'trousers') });
    r.box(`${P}-${s}-Foot`, { parent: `${P}-${s}-Calf`, at: [x, 8, cz], size: [12, 8, 18], offset: [0, -4, 3], uv: uv('Foot', 'boots') });
  }

  // The pole arm reaches forward and up: upper arm swung 50 forward, forearm turned up so the hand closes on the pole.
  // The arm stands right under the pole (BEARER_OFF from the bearer's middle), and the hand's middle is inside it.
  const ax = (side) => cx + side * (side === inner ? BEARER_OFF : 18);
  r.box(`${P}-Pole-Arm`, { parent: `${P}-Torso`, at: [ax(inner), 79, cz], rot: [-50, 0, 0], joins: [`${P}-Torso`], size: [8, 20, 8], offset: [0, -9, 0], uv: uv('Pole-Upper-Arm', 'tunic') });
  // Both halves run on past the elbow, so the tight bend stays closed.
  r.box(`${P}-Pole-Forearm`, { parent: `${P}-Pole-Arm`, pos: [0, -5, 0], rot: [-130, 0, 0], size: [8, 20, 8], offset: [0, -6, 0], stretch: [0.94, 1, 0.94], joins: [`${P}-Pole-Arm`], uv: uv('Pole-Forearm', 'tunic') });
  r.box(`${P}-Pole-Hand`, { parent: `${P}-Pole-Forearm`, pos: [0, -9, 0], size: [9, 9, 9], uv: uv('Hand', 'skin', true) });
  // The free arm hangs, a little bent, ready to swing.
  r.box(`${P}-Free-Arm`, { parent: `${P}-Torso`, at: [ax(-inner), 79, cz], joins: [`${P}-Torso`], size: [8, 16, 8], offset: [0, -7, 0], uv: uv('Upper-Arm', 'tunic') });
  r.box(`${P}-Free-Forearm`, { parent: `${P}-Free-Arm`, pos: [0, -7, 0], rot: [-10, 0, 0], size: [8, 18, 8], offset: [0, -7, 0], stretch: [0.94, 1, 0.94], joins: [`${P}-Free-Arm`], uv: uv('Forearm', 'tunic') });
  r.box(`${P}-Free-Hand`, { parent: `${P}-Free-Forearm`, pos: [0, -9, 0], size: [9, 9, 9], uv: uv('Hand', 'skin', true) });
}

// A pose with every bearer joint turned: a long stride with the free arm swung, to look at and to check joints in.
const BEARERS = ['FL', 'FR', 'BL', 'BR'];
const HINGE_TEST = Object.fromEntries(BEARERS.flatMap((P, i) => {
  const a = i % 2 ? 1 : -1;
  return [
    [`${P}-L-Thigh`, { turn: [35 * a, 0, 0] }], [`${P}-R-Thigh`, { turn: [-35 * a, 0, 0] }],
    [`${P}-L-Calf`, { turn: [30, 0, 0] }], [`${P}-R-Calf`, { turn: [20, 0, 0] }],
    [`${P}-L-Foot`, { turn: [-15, 0, 0] }], [`${P}-Free-Arm`, { turn: [30 * a, 0, 0] }], [`${P}-Free-Forearm`, { turn: [-25, 0, 0] }],
    [`${P}-Head`, { turn: [0, 15 * a, 0] }],
  ];
}));

// ------------------------------------------------------------------ the paint
// Colours are measured ramps (kit paint/measure.mjs --ramp), 2026-12-08, game 0.7.7:
//   WOOD   Village furniture wood: Blocks/Decorative_Sets/Village/Table, Chair and Wardrobe textures (hue 30:75)
//   CLOTH  the Royal Magic couch's teal green: Blocks/Decorative_Sets/Royal_Magic/Couch and Chair textures (hue 150:220)
//   GOLD   vanilla gold metal: Blocks/Structures/Pillars/Pillar_Base_Textures/Metal_Gold.png (L 60 to 88); its darks
//          from that texture's shadow group (L 16, hue 46), joined by eye at L 28 and 44
// The model is flat shaded, so paintRig adds all the light from above; recipes lay down material only.
const WOOD = ramp([[8, 4.7, 7.2], [12, 10.4, 9.6], [16, 11.9, 11.9], [20, 14.6, 14.1], [24, 16.6, 16.4], [28, 17.6, 18.4], [32, 17.7, 21], [36, 17.1, 23.5], [40, 16.8, 25.3], [44, 17, 28.8], [48, 15.8, 30.4]]);
const CLOTH = ramp([[16, -10.1, -4.2], [20, -10.5, -6.9], [24, -12.5, -6], [28, -16.5, -3.8], [32, -19.1, -2.2], [36, -23.2, 1.5], [40, -27, 5.5], [44, -32.4, 10.9], [48, -35.2, 15.4], [52, -38.3, 19.9], [56, -41.2, 23]]);
const GOLD = ramp([[16, 18, 22], [28, 26, 36], [44, 30, 50], [60, 30.7, 63.3], [64, 25.9, 64.6], [68, 19.8, 65.9], [72, 15.6, 67.1], [76, 12.8, 67.7], [80, 9.3, 68], [84, 2.9, 65.3], [88, -4.7, 59.4]]);
const IVORY = lch(84, 9, 85);
// Painted so the finished wood lands on the Village chair's own lightness (L 16.5 dark, 23.3 face, 27.8 light) after
// grooves and light, and the green on the couch's
// (most of its texels L 20 to 40). A first pass lifted the wood to L 32 and Gibson called it washed out.
const TONE = { wood: 20, seam: 11, post: 21, pole: 21, shingle: 18, cloth: 40, cushion: 43, gold: 68 };

// The way a box face's long side runs along a given axis of the part ('p' across, 'q' down, or null).
const along = (f, axis) => (f.axisAlong('p').axis === axis ? 'p' : f.axisAlong('q').axis === axis ? 'q' : null);

/**
 * Boards of uneven width running along the longer side. Each board is shaded as a rounded plank: lit along its upper
 * edge, darker toward the groove below, with grain streaks and a few knots, as vanilla's Village planks are painted.
 */
function boards(f, board = 7, L = TONE.wood) {
  f.fill(WOOD.tone(L));
  const runsP = f.w >= f.h, across = runsP ? f.h : f.w, len = runsP ? f.w : f.h, r = rng(f.seed);
  const edges = [0];
  while (across - edges[edges.length - 1] > board * 1.5) edges.push(edges[edges.length - 1] + Math.max(4, Math.round(board * (0.75 + r() * 0.6))));
  edges.push(across);
  const tint = edges.map(() => (r() - 0.5) * 7);
  const grain = runsP ? valueNoise(f.seed ^ 0x62, 13, 1.3) : valueNoise(f.seed ^ 0x62, 1.3, 13);
  const knots = edges.slice(0, -1).map((e, k) => (r() < 0.5 ? { at: Math.floor(r() * len), mid: (e + edges[k + 1]) / 2 } : null));
  f.tone((p, q) => {
    const v = runsP ? q : p, u = runsP ? p : q;
    let k = 0;
    while (k < edges.length - 2 && v >= edges[k + 1]) k++;
    const t = (v - edges[k] + 0.5) / (edges[k + 1] - edges[k]); // 0 at the board's upper edge, 1 at its lower
    const bevel = 5 * (1 - t) - 4 * t * t;
    const knot = knots[k] ? -7 * Math.max(0, 1 - Math.hypot((u - knots[k].at) / 2.2, v + 0.5 - knots[k].mid) / 1.6) : 0;
    return tint[k] + bevel + (grain(p, q) - 0.5) * 9 + knot;
  });
  f.mottle(1.2, 7);
  for (const e of edges.slice(1, -1)) runsP ? f.seamH(e, 0, f.w, -14, 4) : f.seamV(e, 0, f.h, -14, 3);
  return f;
}
/** Polished gold: a bright sheen high on each face, shading down to warm brown, with soft wear. */
function gold(f) {
  f.fill(GOLD.tone(TONE.gold)).mottle(1.6, 5);
  const worn = valueNoise(f.seed ^ 0x47, 6);
  f.tone((p, q) => {
    const t = f.h > 1 ? q / (f.h - 1) : 0.5;
    return 7 - 16 * t + 8 * Math.exp(-((t - 0.25) ** 2) / 0.01) - 6 * sstep(0.65, 0.95, worn(p, q));
  });
  return f;
}
/** A carved post: vertical grain, a spiral groove with a lit lip, rounded corners, gold caps at foot and head. */
function post(f) {
  if (f.kind !== 'side') return gold(f);
  f.fill(WOOD.tone(TONE.post));
  const grain = valueNoise(f.seed ^ 0x51, 1.3, 11);
  f.tone((p, q) => {
    const across = (p + 0.5) / f.w, m = (p + q) % 10;
    return (grain(p, q) - 0.5) * 9 + 4 * Math.sin(Math.PI * across) - 3 + (m === 0 ? -12 : m === 1 ? 5 : m === 2 ? 2 : 0);
  });
  f.block(0, 0, f.w, 4, GOLD.tone(TONE.gold), 1, true).seamH(4, 0, f.w, -10, 0);
  f.block(0, f.h - 5, f.w, 5, GOLD.tone(TONE.gold - 4), 1, true).seamH(f.h - 6, 0, f.w, -10, 0);
  return f;
}
/** A carrying pole, shaded round: lit along the top, dark below, with long grain and a gold ferrule near each end. */
function pole(f) {
  const long = along(f, 'z');
  if (!long) return f.fill(WOOD.tone(TONE.seam + 6)).mottle(1, 4).tone((p, q) => -4 * Math.hypot(p + 0.5 - f.w / 2, q + 0.5 - f.h / 2) / 3); // end grain
  f.fill(WOOD.tone(TONE.pole));
  const grain = long === 'p' ? valueNoise(f.seed ^ 0x33, 17, 1.3) : valueNoise(f.seed ^ 0x33, 1.3, 17);
  const span = long === 'p' ? f.h : f.w;
  f.tone((p, q) => {
    const t = ((long === 'p' ? q : p) + 0.5) / span;
    return (grain(p, q) - 0.5) * 9 + 5 * Math.sin(Math.PI * t) - 3 * t;
  });
  const len = long === 'p' ? f.w : f.h;
  for (const at of [4, len - 8]) long === 'p' ? f.block(at, 0, 4, f.h, GOLD.tone(TONE.gold), 1, true) : f.block(0, at, f.w, 4, GOLD.tone(TONE.gold), 1, true);
  return f;
}
/** Roof tiers: rows of wooden shingles, each row in the shadow of the one above and lit at its own lower edge. */
function shingles(f) {
  if (f.kind !== 'side') return boards(f, 6, TONE.shingle - 2);
  f.fill(WOOD.tone(TONE.shingle));
  const r = rng(f.seed), grain = valueNoise(f.seed ^ 0x19, 1.2, 5);
  f.tone((p, q) => {
    const row = Math.floor(q / 4), qq = q - row * 4, shift = row % 2 ? 3 : 0;
    const col = Math.floor((p + shift) / 6), pp = (p + shift) - col * 6;
    const d = ((col * 7 + row * 13 + (f.seed & 15)) % 5) - 2;
    return d * 1.6 - 9 + qq * 4.5 + (pp === 0 ? 2 : pp === 5 ? -5 : 0) + (grain(p, q) - 0.5) * 6;
  });
  for (let q0 = 3; q0 < f.h; q0 += 4) f.seamH(q0, 0, f.w, -6, 0);
  return f;
}
/** The ceiling slab: boards, with a gold band round its side under the roof. */
function ceiling(f) {
  boards(f, 8);
  if (f.kind === 'side') f.block(0, f.h - 3, f.w, 2, GOLD.tone(TONE.gold), 1, true);
  return f;
}
/** The base: boards, and a gold strip along the top of each side. */
function base(f) {
  boards(f, 7);
  if (f.kind === 'side') f.block(0, 0, f.w, 2, GOLD.tone(TONE.gold - 2), 1, true);
  return f;
}
/**
 * Tufted green upholstery: each button pulls the cloth into a deep dimple, and the cloth between puffs up, lit on its
 * upper side and shaded under, as the Royal Magic couch's cushions are painted. A small gold button in each dimple.
 */
function cushion(f) {
  f.fill(CLOTH.tone(TONE.cushion)).mottle(1.4, 6);
  const step = 10;
  const at = (p, q) => {
    const row = Math.round((q - 4) / step), shift = ((row % 2) + 2) % 2 ? step / 2 : 0;
    const cx = Math.round((p - 4 - shift) / step) * step + 4 + shift, cy = row * step + 4;
    return [p + 0.5 - cx, q + 0.5 - cy];
  };
  f.tone((p, q) => {
    const [dx, dy] = at(p, q), d = Math.hypot(dx, dy);
    const dimple = d < 3.5 ? -12 * (1 - d / 3.5) : 0;
    const puff = d >= 3.5 ? 5 * Math.sin(Math.min(1, (d - 3.5) / 3.5) * Math.PI / 2) - 2.2 * (dy / 5) : 0; // lit above, darker below
    return dimple + puff;
  });
  if (f.kind !== 'under' && f.w >= 12 && f.h >= 12)
    for (let q = 4; q < f.h - 1; q += step) for (let p = 4 + (((q - 4) / step) % 2 ? step / 2 : 0); p < f.w - 1; p += step) f.block(p, q, 1, 1, GOLD.tone(TONE.gold + 4), 1, true);
  return f;
}
/** A curtain: green cloth in deep vertical folds that darken toward the hem, an ivory edge and a gold fringe. */
function curtain(f) {
  f.fill(CLOTH.tone(TONE.cloth));
  f.tone((p, q) => {
    const fold = Math.sin((p + 0.5) * 1.15);
    return 8 * fold - 3 + (fold > 0.85 ? 3 : 0) - 7 * (q / f.h);
  });
  for (let q = 0; q < f.h; q++) f.put(f.w - 1, q, IVORY, 0.9);
  for (let p = 0; p < f.w; p++) {
    f.put(p, f.h - 3, GOLD.tone(TONE.gold), 1);
    f.put(p, f.h - 2, GOLD.tone(TONE.gold - 8), 1);
    if (p % 2 === 0) f.put(p, f.h - 1, GOLD.tone(TONE.gold - 14), 1);
    else f.cut(p, f.h - 1);
  }
  f.block(0, 0, f.w, 2, GOLD.tone(TONE.gold - 4), 1, true); // the rod it hangs from
  return f;
}
const BY_ISLAND = {
  Base: base, Post: post, Pole: pole, Ceiling: ceiling, 'Roof-1': shingles, 'Roof-2': shingles, 'Roof-3': shingles,
  Cushion: cushion, Backrest: cushion, Curtain: curtain, 'Curtain-Front': curtain, Seat: (f) => boards(f, 6, TONE.wood - 3),
};
const BY_MATERIAL = { default: (f) => boards(f), wood: (f) => boards(f), brass: gold, cloth: curtain, cushion };

// ------------------------------------------------------------------ build, check, write
const problems = [];
const rig = buildModel();
// --peek <name,...>: print where parts sit at rest (pivot and box centre in model space), for placing them.
if (process.argv.includes('--peek')) {
  for (const n of process.argv[process.argv.indexOf('--peek') + 1].split(',')) {
    const w = rig.nodes.get(n)?.world;
    console.log(n, w ? `pivot ${[w.pivot.x, w.pivot.y, w.pivot.z].map((v) => v.toFixed(1))} centre ${[w.centre.x, w.centre.y, w.centre.z].map((v) => v.toFixed(1))}` : 'missing');
  }
  process.exit(0);
}
const hidden = hiddenFaces(rig, { loose: /^(FL|FR|BL|BR)-/ });
const sheet = rig.unwrap({ gutter: 2, hidden });
const built = checkRig(NAME, rig, sheet);
problems.push(...built.problems);
const names = namesOf(built.model);
const hingeTest = poseClip(BUILTIN_BEARERS ? HINGE_TEST : { Litter: { turn: [0, 0, 0] } }, { names });
const poses = [{ anim: hingeTest, frame: 60, label: 'hinge test' }];
const joints = checkJoints(NAME, rig, built.model, { anchor: 'Base', poses });
problems.push(...joints.problems, ...checkHidden(NAME, built.model, hidden, poses).problems);
const entity = checkEntity(`${NAME} entity`, [built.model]);
problems.push(...entity.problems);

console.log(`model kit ${KIT_VERSION}`);
console.log(report(NAME, rig, sheet, built.nodes));
console.log(entity.line);
for (const note of joints.notes) console.log(note);
const size = sizeOf(built.model, { scale: 1 });
console.log(`${NAME}: ${size.units.map((v) => Math.round(v)).join(' x ')} units, ${size.blocks.join(' x ')} blocks (width, height, depth). A player is 1.85 blocks tall.`);
if (problems.length) {
  console.error(`\n${problems.length} problem(s):\n- ${problems.join('\n- ')}`);
  process.exit(1);
}
if (CHECK_ONLY) {
  console.log('\nChecks passed (nothing written).');
  process.exit(0);
}
const write = (file, data) => { fs.mkdirSync(path.dirname(file), { recursive: true }); fs.writeFileSync(file, data); };
const json = (v) => JSON.stringify(v, null, 2) + '\n';
const guide = rig.texture(MATERIALS);
const painted = paintRig(rig, { byIsland: BY_ISLAND, byMaterial: BY_MATERIAL });
for (const bad of clearBoxTexels(painted)) problems.push(`${NAME}, painted: ${bad} is see-through on a box face`);
if (problems.length) { console.error(problems.join('\n')); process.exit(1); }
write(path.join(OUT, 'Common', DIR, 'Model.blockymodel'), json(built.model));
writePng(path.join(OUT, 'Common', DIR, 'Texture.png'), sheet.width, sheet.height, guide);
writePng(path.join(OUT, 'Common', DIR, 'Texture_Painted.png'), painted.width, painted.height, painted.rgba);

// Every animation set the Horse has, so a ridden litter never falls back to a pose it lacks: each maps to Idle, Walk or Run.
const anim = (clip, extra = {}) => ({ Animations: [{ Animation: `${DIR}/Animations/${clip}.blockyanim`, ...extra }] });
const SETS = {
  Idle: ['Idle', 'Crouch', 'Alerted', 'Curious', 'Hurt', 'Death', 'Laydown', 'Sleep', 'Wake', 'Spawn', 'Eat', 'LookAround', 'Neigh', 'FlyIdle', 'SwimIdle', 'SwimFloat', 'SwimSink', 'FluidIdle', 'Fall', 'GreetAnimation'],
  Walk: ['Walk', 'WalkBackward', 'CrouchWalk', 'CrouchWalkBackward', 'Fly', 'FlyBackward', 'Swim', 'SwimBackward', 'FluidWalk', 'FluidWalkBackward', 'SwimDive', 'SwimDiveBackward'],
  Run: ['Run', 'Jump', 'JumpWalk', 'JumpRun', 'FlyFast', 'SwimFast', 'SwimJump', 'FluidRun', 'SwimDiveFast'],
};
// The Horse plays these once; keep them one-shot so the engine never loops them over the walk.
const ONCE = new Set(['Jump', 'JumpWalk', 'JumpRun', 'Alerted', 'Hurt', 'Death', 'Laydown', 'Wake', 'Spawn', 'LookAround', 'Neigh', 'SwimJump', 'GreetAnimation']);
const AnimationSets = {};
for (const [clip, keys] of Object.entries(SETS)) for (const k of keys) AnimationSets[k] = anim(clip, { ...(clip === 'Idle' ? {} : { BlendingDuration: 0.15 }), ...(ONCE.has(k) ? { Looping: false } : {}) });
write(path.join(OUT, 'Server/Models/Eternia', `${ASSET}.json`), json({
  Model: `${DIR}/Model.blockymodel`,
  Texture: `${DIR}/Texture_Painted.png`, // approved by Gibson 2026-12-08; Texture.png is the guide
  EyeHeight: 2.5,
  // Horse sized, so the mount moves like one; the bearers and pole ends are drawn outside it.
  HitBox: { Max: { X: 0.45, Y: 2.8, Z: 0.45 }, Min: { X: -0.45, Y: 0, Z: -0.45 } },
  AnimationSets,
  MinScale: 1,
  MaxScale: 1,
}));
// The bearers: the vanilla Player with clips that hold a pole on the right or the left shoulder. LitterBearers.java
// dresses each one in livery through the player skin system, so their cosmetics are real ones.
for (const side of ['Right', 'Left'])
  write(path.join(OUT, 'Server/Models/Eternia', `Eternia_Litter_Bearer_${side}.json`), json({
    Parent: 'Player',
    AnimationSets: Object.fromEntries(['Idle', 'Walk', 'Run'].map((k) => [k, anim(`Bearer_${side}_${k}`, k === 'Idle' ? {} : { BlendingDuration: 0.15 })])),
  }));
const map = drawUvMap(sheet, guide);
fs.mkdirSync(PREVIEW, { recursive: true });
writePng(path.join(PREVIEW, 'uv_map.png'), map.width, map.height, map.rgba);
write(path.join(PREVIEW, 'HingeTest.blockyanim'), json(hingeTest));
console.log(`\nChecks passed. Files written.`);
