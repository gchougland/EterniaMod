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
import { Rig, hiddenFaces, checkRig, checkJoints, checkHidden, checkEntity, report, sizeOf, namesOf, poseClip, writePng, drawUvMap, KIT_VERSION } from './kit/index.mjs';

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
write(path.join(OUT, 'Common', DIR, 'Model.blockymodel'), json(built.model));
writePng(path.join(OUT, 'Common', DIR, 'Texture.png'), sheet.width, sheet.height, guide);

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
  Texture: `${DIR}/Texture.png`,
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
