// The checks a model build runs before it writes anything. Each returns { problems: [strings] } (an empty list
// is a pass) plus whatever it counted, so the build script decides what to print and when to stop:
//
//   const problems = [];
//   const out = checkRig('Turret', rig, sheet);            problems.push(...out.problems);
//   problems.push(...checkJoints('Turret', rig, out.model, { anchor: 'Base' }).problems);
//   if (problems.length) { console.error(problems.join('\n')); process.exit(1); }
//
// A check is only worth trusting once it has been seen to fail: break the model on purpose once and run it.
import { walk, countNodes, pose } from './blocky.mjs';
import { solids, openJoints, looseContacts, sharedPlanes } from './joints.mjs';
import { exposedFaces } from './hidden.mjs';

/**
 * What the game is known to draw. A model file holds 255 nodes (the Blockbench plugin's limit, and what the game
 * displays). An entity is a model plus its default attachments: the client's model shader declares 256 node
 * matrices, and the largest entity vanilla ships (Goblin_Gobliterator_Phase1) has 326 nodes of which 249 are
 * drawn shapes. Which of the two counts the client caps is not proven, so an entity is held to both.
 */
export const LIMITS = { nodesPerFile: 255, nodesPerEntity: 326, shapesPerEntity: 249 };

/** Every node name of a written model, as a Set. */
export const namesOf = (model) => {
  const names = new Set();
  walk(model.nodes, (n) => names.add(n.name));
  return names;
};
/** How many boxes and quads a written model has. Hidden ones count: each still needs its matrix. */
export const shapesOf = (model) => {
  let n = 0;
  walk(model.nodes, (node) => {
    if ((node.shape?.type ?? 'none') !== 'none') n++;
  });
  return n;
};
/** Every node name the clips in a list of parsed .blockyanim files animate: names a new model must not take by accident. */
export const animatedNames = (clips) => new Set(clips.flatMap((clip) => Object.keys(clip?.nodeAnimations || {})));

/**
 * Writes a rig out and checks the result as the game will read it: node count, sheet size, whole-number sizes,
 * names, and every face on exactly the rectangle the unwrap gave it.
 *   forbidden  names the model may not use (a vanilla rig it sits with, the model an attachment hangs on)
 *   allow      names among those it uses on purpose (cloth names a vanilla clip already animates)
 * Returns { model, nodes, problems }.
 */
export function checkRig(label, rig, sheet, { forbidden = new Set(), allow = new Set(), limits = LIMITS } = {}) {
  const problems = [];
  const fail = (msg) => problems.push(`${label}: ${msg}`);
  const model = rig.toModel();
  const nodes = countNodes(model);
  if (nodes > limits.nodesPerFile) fail(`${nodes} nodes, a model file may hold ${limits.nodesPerFile}`);
  if (sheet.width % 32 || sheet.height % 32) fail(`texture ${sheet.width}x${sheet.height} is not a multiple of 32`);
  walk(model.nodes, (node) => {
    const s = node.shape.settings.size;
    if (s && Object.values(s).some((v) => !Number.isInteger(v))) fail(`${node.name} has a fractional size`);
    if (forbidden.has(node.name) && !allow.has(node.name) && !node.shape.settings.isPiece) fail(`node name "${node.name}" is already used by a rig this model sits with`);
  });
  // Each face as the game reads it (offset = top-left vertex, then mirror, then angle) must land exactly on
  // the rectangle the unwrap gave it.
  const rects = rig.faceRects();
  const want = new Map(rects.map((r) => [`${r.node}.${r.face}`, r]));
  const ROT = { 0: [1, 0, 0, 1], 90: [0, -1, 1, 0], 180: [-1, 0, 0, -1], 270: [0, 1, -1, 0] }; // [xx, xy, yx, yy]
  const DIMS = { front: ['x', 'y'], back: ['x', 'y'], left: ['z', 'y'], right: ['z', 'y'], top: ['x', 'z'], bottom: ['x', 'z'] };
  walk(model.nodes, (node) => {
    const size = node.shape.settings.size;
    for (const [face, l] of Object.entries(node.shape.textureLayout)) {
      const [W, H] = node.shape.type === 'quad' ? [size.x, size.y] : DIMS[face].map((k) => size[k]);
      const m = ROT[l.angle];
      const a = (l.mirror.x ? -1 : 1) * W;
      const b = (l.mirror.y ? -1 : 1) * H;
      const xs = [0, m[0] * a, m[1] * b, m[0] * a + m[1] * b].map((v) => v + l.offset.x);
      const ys = [0, m[2] * a, m[3] * b, m[2] * a + m[3] * b].map((v) => v + l.offset.y);
      const got = [Math.min(...xs), Math.min(...ys), Math.max(...xs) - Math.min(...xs), Math.max(...ys) - Math.min(...ys)];
      const r = want.get(`${node.name}.${face}`);
      if (!r || got[0] !== r.x || got[1] !== r.y || got[2] !== r.w || got[3] !== r.h) fail(`${node.name}.${face} maps to ${got} but was laid out at ${r ? [r.x, r.y, r.w, r.h] : 'nothing'}`);
    }
  });
  // Faces must stay on the sheet, and two faces may only overlap when they share an island.
  for (const r of rects) if (r.x < 0 || r.y < 0 || r.x + r.w > sheet.width || r.y + r.h > sheet.height) fail(`${r.node}.${r.face} leaves the texture`);
  const owner = new Int32Array(sheet.width * sheet.height).fill(-1);
  const keys = [...rig.islands.keys()];
  overlap: for (const r of rects) {
    const k = keys.indexOf(r.island);
    for (let y = Math.max(0, r.y); y < Math.min(sheet.height, r.y + r.h); y++) for (let x = Math.max(0, r.x); x < Math.min(sheet.width, r.x + r.w); x++) {
      const i = y * sheet.width + x;
      if (owner[i] !== -1 && owner[i] !== k) {
        fail(`islands "${keys[owner[i]]}" and "${r.island}" overlap at ${x},${y}`);
        break overlap;
      }
      owner[i] = k;
    }
  }
  return { model, nodes, problems };
}

/**
 * One line that makes the UV sharing visible, for the build's output and for whoever paints:
 * "Turret: 31 nodes, 22 shapes, 118 faces on 34 painted rectangles in 12 islands, sheet 96x64 (71% used)".
 */
export function report(label, rig, sheet, nodes) {
  const shapes = [...rig.nodes.values()].filter((x) => x.uv).length;
  const rects = rig.faceRects();
  const unique = new Set(rects.map((r) => `${r.x},${r.y},${r.w},${r.h}`)).size;
  return `${label}: ${nodes} nodes, ${shapes} shapes, ${rects.length} faces on ${unique} painted rectangles in ${rig.islands.size} islands, sheet ${sheet.width}x${sheet.height} (${Math.round(sheet.fill * 100)}% used)`;
}

/**
 * How the parts meet (joints.mjs): nothing may float or hang by an edge, and no two faces may share a plane
 * where they show.
 *   anchor    name of a part that is the body (used when there is no context)
 *   context   solids() of the rig an attachment is worn on, or of the model it hangs in
 *   accepted  { name: reason } for parts that are meant to stand clear. They are returned in `notes`, not
 *             hidden, and listing one that is in fact joined is a problem (the list has gone stale).
 *   poses     extra pose() options to check as well as the rest pose: [{ anim, frame, label }], for a clip that
 *             turns every hinge or a special pose. Shared planes are only looked for at rest.
 * Returns { problems, notes, loose }: `loose` lists tilted parts that touch a neighbour without being joined to
 * it (a list to look through, not a verdict).
 */
export function checkJoints(label, rig, model, { anchor = null, context = [], accepted = {}, poses = [] } = {}) {
  const problems = [];
  const notes = [];
  const parts = solids(model);
  const open = openJoints(parts, { anchor, context, declared: rig.declaredJoints() });
  for (const j of open) {
    const why = accepted[j.name] ?? accepted[j.name.replace(/^R-/, 'L-')];
    if (why) continue;
    problems.push(`${label}: ${j.name} is not joined to the model (${j.quad ? 'a plane' : 'its best face is'} ${j.miss.toFixed(2)} short of ${j.near})`);
  }
  for (const name of Object.keys(accepted)) if (!open.some((j) => j.name === name)) problems.push(`${label}: "${name}" is listed as standing clear but is joined now: remove it from the list`);
  for (const p of sharedPlanes(parts, { context })) problems.push(`${label}: ${p.a} and ${p.b} share a plane over ${p.area.toFixed(1)} square units`);
  for (const [name, why] of Object.entries(accepted)) notes.push(`${label}: ${name} stands clear on purpose (${why})`);
  for (const opts of poses) {
    const posed = solids(model, opts);
    for (const j of openJoints(posed, { anchor, context, declared: rig.declaredJoints() })) {
      if (accepted[j.name] ?? accepted[j.name.replace(/^R-/, 'L-')]) continue;
      problems.push(`${label}, ${opts.label ?? 'posed'}: ${j.name} comes away from the model (${j.miss.toFixed(2)} short of ${j.near})`);
    }
  }
  return { problems, notes, loose: looseContacts(parts, { context }) };
}

/**
 * Faces left undrawn (hidden.mjs hiddenFaces) must stay covered in every pose: at rest, and posed by each of
 * `poses` ([{ anim, frame, label }], as for pose()). An undrawn face that shows is a hole into the part.
 */
export function checkHidden(label, model, hidden, poses = []) {
  const problems = [];
  for (const opts of [{ label: 'at rest' }, ...poses]) for (const bad of exposedFaces(model, hidden, opts)) problems.push(`${label}, ${opts.label ?? 'posed'}: ${bad} is left undrawn but is not covered`);
  return { problems };
}

/**
 * One entity in game is a model and its default attachments, merged by the client. `models` are the written
 * models (or parsed .blockymodel files, a vanilla rig included). Returns { nodes, shapes, problems, line }.
 */
export function checkEntity(label, models, limits = LIMITS) {
  const nodes = models.reduce((s, m) => s + countNodes(m), 0);
  const shapes = models.reduce((s, m) => s + shapesOf(m), 0);
  const problems = [];
  if (nodes > limits.nodesPerEntity) problems.push(`${label}: ${nodes} nodes once merged; vanilla's largest entity has ${limits.nodesPerEntity}`);
  if (shapes > limits.shapesPerEntity) problems.push(`${label}: ${shapes} drawn shapes once merged; vanilla's largest entity has ${limits.shapesPerEntity}`);
  return { nodes, shapes, problems, line: `${label}: ${nodes} of ${limits.nodesPerEntity} nodes, ${shapes} of ${limits.shapesPerEntity} drawn shapes` };
}

/**
 * An attachment's roots are pieces named after nodes of the model it hangs on. Each must name a node that
 * exists, and stand, in its own file, exactly where that node stands at rest: the game ignores a piece's own
 * position and rotation, but with them right the attachment opens in Blockbench with everything in place.
 * `attachment` and `base` are written models. Returns { problems }.
 */
export function checkPieces(label, attachment, base) {
  const problems = [];
  const bones = new Map();
  for (const p of pose(base)) if (!bones.has(p.node.name)) bones.set(p.node.name, p);
  const far = (a, b) => Math.hypot(a.x - b.x, a.y - b.y, a.z - b.z);
  const roots = new Set(attachment.nodes);
  for (const piece of pose(attachment)) {
    if (!roots.has(piece.node)) continue;
    if (!piece.node.shape?.settings?.isPiece || (piece.node.shape.type ?? 'none') !== 'none') {
      problems.push(`${label}: root "${piece.node.name}" is not a shapeless piece, so the game leaves it at the model's origin`);
      continue;
    }
    const bone = bones.get(piece.node.name);
    if (!bone) {
      problems.push(`${label}: piece "${piece.node.name}" names no node of the model it attaches to`);
      continue;
    }
    const same = Math.abs(piece.rot.x * bone.rot.x + piece.rot.y * bone.rot.y + piece.rot.z * bone.rot.z + piece.rot.w * bone.rot.w);
    if (far(piece.centre, bone.centre) > 0.01 || same < 0.999999) problems.push(`${label}: the piece "${piece.node.name}" does not stand where that node does (the file would open out of place in Blockbench)`);
  }
  return { problems };
}

/**
 * A block model against the cells its block takes up. `cells` is [wide, high, deep] with the model's origin at
 * the bottom centre of that footprint (give `bounds: { min, max }` in units instead when it is not), 32 units a
 * cell. Geometry that leaves the cells sideways pokes into the block next door, and geometry below the floor is
 * buried: both are problems. Standing taller than the cells is a note, since vanilla does it (the Village
 * chair's back rises 8 units past its cell). `slack` is how far a part may cross a boundary unremarked.
 */
export function checkCell(label, model, { cells = [1, 1, 1], unitsPerBlock = 32, bounds = null, slack = 0.5 } = {}) {
  const size = sizeOf(model, { unitsPerBlock });
  const box = bounds ?? {
    min: [(-cells[0] * unitsPerBlock) / 2, 0, (-cells[2] * unitsPerBlock) / 2],
    max: [(cells[0] * unitsPerBlock) / 2, cells[1] * unitsPerBlock, (cells[2] * unitsPerBlock) / 2],
  };
  const problems = [];
  const notes = [];
  const n = (v) => Number(v.toFixed(2));
  ['x', 'y', 'z'].forEach((axis, i) => {
    const under = box.min[i] - size.min[i];
    const over = size.max[i] - box.max[i];
    if (axis === 'y') {
      if (under > slack) problems.push(`${label}: the model goes ${n(under)} units below the floor of its block`);
      if (over > slack) notes.push(`${label}: stands ${n(over)} units taller than its ${cells[1]} cell(s); make sure the hitbox and what may be placed above allow for it`);
    } else {
      if (under > slack) problems.push(`${label}: the model leaves its cell(s) by ${n(under)} units toward -${axis.toUpperCase()}, into the block next door`);
      if (over > slack) problems.push(`${label}: the model leaves its cell(s) by ${n(over)} units toward +${axis.toUpperCase()}, into the block next door`);
    }
  });
  return { problems, notes, bounds: box, size };
}

/** The size of a written model in units and in blocks at a scale: { min, max, units: [x, y, z], blocks: [x, y, z] }. */
export function sizeOf(model, { scale = 1, unitsPerBlock = 64 } = {}) {
  const min = [Infinity, Infinity, Infinity];
  const max = [-Infinity, -Infinity, -Infinity];
  for (const p of pose(model)) {
    if (!p.min || p.node.shape?.visible === false) continue;
    ['x', 'y', 'z'].forEach((k, i) => {
      min[i] = Math.min(min[i], p.min[k]);
      max[i] = Math.max(max[i], p.max[k]);
    });
  }
  const units = max.map((v, i) => v - min[i]);
  return { min, max, units, blocks: units.map((v) => Number(((v * scale) / unitsPerBlock).toFixed(2))) };
}
