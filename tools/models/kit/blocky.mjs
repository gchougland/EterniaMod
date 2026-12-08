// Shared maths and helpers for .blockymodel / .blockyanim files.
// Conventions (Hytale): right-handed, Y up, front = +Z, a character's right side is -X,
// 1 unit = 1 texel, 64 units per block for entities. Children hang off the parent's box centre.
import fs from 'node:fs';

export const readJson = (file) => JSON.parse(fs.readFileSync(file, 'utf8').replace(/^﻿/, ''));

// ---------------------------------------------------------------- vectors / quaternions
export const v3 = (x = 0, y = 0, z = 0) => ({ x, y, z });
export const vadd = (a, b) => ({ x: a.x + b.x, y: a.y + b.y, z: a.z + b.z });
export const vsub = (a, b) => ({ x: a.x - b.x, y: a.y - b.y, z: a.z - b.z });
export const vscale = (a, s) => ({ x: a.x * s, y: a.y * s, z: a.z * s });
export const vmul = (a, b) => ({ x: a.x * b.x, y: a.y * b.y, z: a.z * b.z });

export const QID = Object.freeze({ x: 0, y: 0, z: 0, w: 1 });
export const qmul = (a, b) => ({
  w: a.w * b.w - a.x * b.x - a.y * b.y - a.z * b.z,
  x: a.w * b.x + a.x * b.w + a.y * b.z - a.z * b.y,
  y: a.w * b.y - a.x * b.z + a.y * b.w + a.z * b.x,
  z: a.w * b.z + a.x * b.y - a.y * b.x + a.z * b.w,
});
export const qnorm = (q) => {
  const l = Math.hypot(q.x, q.y, q.z, q.w) || 1;
  return { x: q.x / l, y: q.y / l, z: q.z / l, w: q.w / l };
};
export const qinv = (q) => ({ x: -q.x, y: -q.y, z: -q.z, w: q.w });
export const qrot = (q, v) => {
  const r = qmul(qmul(q, { w: 0, x: v.x, y: v.y, z: v.z }), qinv(q));
  return { x: r.x, y: r.y, z: r.z };
};
const axisQ = (ax, deg) => {
  const h = (deg * Math.PI) / 360;
  const s = Math.sin(h);
  return { x: ax === 'x' ? s : 0, y: ax === 'y' ? s : 0, z: ax === 'z' ? s : 0, w: Math.cos(h) };
};
/** Degrees about the node's own X, then Y, then Z (the same convention animation_build uses). */
export const qEuler = (x = 0, y = 0, z = 0) => qnorm(qmul(qmul(axisQ('x', x), axisQ('y', y)), axisQ('z', z)));
export const qnlerp = (a, b, t) => {
  const dot = a.x * b.x + a.y * b.y + a.z * b.z + a.w * b.w;
  const s = dot < 0 ? -1 : 1;
  return qnorm({
    x: a.x + (s * b.x - a.x) * t,
    y: a.y + (s * b.y - a.y) * t,
    z: a.z + (s * b.z - a.z) * t,
    w: a.w + (s * b.w - a.w) * t,
  });
};
/** Rounds away float noise so files are stable and readable. */
export const tidy = (n, digits = 5) => {
  const r = Number(n.toFixed(digits));
  return Object.is(r, -0) ? 0 : r;
};

// ---------------------------------------------------------------- model traversal
export function walk(nodes, fn, parent = null, depth = 0) {
  for (const node of nodes) {
    fn(node, parent, depth);
    if (node.children) walk(node.children, fn, node, depth + 1);
  }
}
export const countNodes = (model) => {
  let n = 0;
  walk(model.nodes, () => n++);
  return n;
};
export const findNode = (model, name) => {
  let hit = null;
  walk(model.nodes, (n) => {
    if (!hit && n.name === name) hit = n;
  });
  return hit;
};

// ---------------------------------------------------------------- animation sampling
const ease = (a) => {
  // The client's "smooth": rational cubic Bezier, control values (0, .05, .95, 1), weights (2, 1, 2, 1).
  const b = [(1 - a) ** 3, 3 * (1 - a) ** 2 * a, 3 * (1 - a) * a ** 2, a ** 3];
  const P = [0, 0.05, 0.95, 1];
  const W = [2, 1, 2, 1];
  let num = 0;
  let den = 0;
  for (let i = 0; i < 4; i++) {
    num += b[i] * W[i] * P[i];
    den += b[i] * W[i];
  }
  return num / den;
};
function sampleChannel(keys, frame, duration, kind, hold = false) {
  if (!keys || !keys.length) return null;
  const sorted = [...keys].sort((a, b) => a.time - b.time);
  if (sorted.length === 1) return sorted[0].delta;
  let before = null;
  let after = null;
  for (const k of sorted) {
    if (k.time <= frame) before = k;
    if (k.time >= frame && !after) after = k;
  }
  // As the client closes a track: before the first key it comes from the last key one clip earlier; past the
  // last key it holds that value (holdLastKeyframe) or runs on to the first key one clip later.
  let t0;
  let t1;
  if (!before) {
    before = sorted[sorted.length - 1];
    t0 = before.time - duration;
  } else t0 = before.time;
  if (!after) {
    if (hold) return before.delta;
    after = sorted[0];
    t1 = after.time + duration;
  } else t1 = after.time;
  if (t1 === t0) return before.delta;
  let a = (frame - t0) / (t1 - t0);
  if ((before.interpolationType || 'smooth') === 'smooth') a = ease(a);
  if (kind === 'quat') return qnlerp(before.delta, after.delta, a);
  return {
    x: before.delta.x + (after.delta.x - before.delta.x) * a,
    y: before.delta.y + (after.delta.y - before.delta.y) * a,
    z: before.delta.z + (after.delta.z - before.delta.z) * a,
  };
}

// ---------------------------------------------------------------- posing
/**
 * World-space placement of every node, at rest or posed by a clip at a frame. A clip that holds its last
 * keyframe (holdLastKeyframe, as poseClip writes) keeps its pose from that key to the end; any other runs on
 * toward its first key, so its last frame is the rest pose again: sample such a clip at the key, not at the end.
 * Returns an array of { node, parent, depth, pivot, rot, centre, half, corners, min, max } in file order.
 * `half` already includes stretch (rest x animated).
 */
export function pose(model, { anim = null, frame = 0, rootCentre = v3(), rootRot = QID } = {}) {
  const out = [];
  const state = new Map();
  walk(model.nodes, (node, parent, depth) => {
    const p = parent ? state.get(parent) : { centre: rootCentre, rot: rootRot };
    const shape = node.shape || {};
    const ch = anim?.nodeAnimations?.[node.name];
    let pos = node.position || v3();
    let ori = node.orientation || QID;
    let stretch = shape.stretch || v3(1, 1, 1);
    if (ch) {
      const hold = anim.holdLastKeyframe === true;
      const dp = sampleChannel(ch.position, frame, anim.duration, 'vec', hold);
      const dq = sampleChannel(ch.orientation, frame, anim.duration, 'quat', hold);
      const ds = sampleChannel(ch.shapeStretch, frame, anim.duration, 'vec', hold);
      if (dp) pos = vadd(pos, dp);
      if (dq) ori = qnorm(qmul(ori, dq));
      if (ds) stretch = vmul(stretch, ds);
    }
    const pivot = vadd(p.centre, qrot(p.rot, pos));
    const rot = qnorm(qmul(p.rot, ori));
    const centre = vadd(pivot, qrot(rot, shape.offset || v3()));
    const rec = { node, parent, depth, pivot, rot, centre, half: null, corners: [], min: null, max: null };
    const size = shape.settings?.size;
    if (size && (shape.type === 'box' || shape.type === 'quad')) {
      let dims;
      if (shape.type === 'box') dims = v3(size.x, size.y, size.z);
      else {
        const n = shape.settings.normal || '+Z';
        if (n.endsWith('X')) dims = v3(0, size.y, size.x);
        else if (n.endsWith('Y')) dims = v3(size.x, 0, size.y);
        else dims = v3(size.x, size.y, 0);
      }
      rec.half = v3((dims.x * Math.abs(stretch.x)) / 2, (dims.y * Math.abs(stretch.y)) / 2, (dims.z * Math.abs(stretch.z)) / 2);
      rec.min = v3(Infinity, Infinity, Infinity);
      rec.max = v3(-Infinity, -Infinity, -Infinity);
      for (const sx of [-1, 1]) for (const sy of [-1, 1]) for (const sz of [-1, 1]) {
        const c = vadd(centre, qrot(rot, v3(sx * rec.half.x, sy * rec.half.y, sz * rec.half.z)));
        rec.corners.push(c);
        for (const k of ['x', 'y', 'z']) {
          rec.min[k] = Math.min(rec.min[k], c[k]);
          rec.max[k] = Math.max(rec.max[k], c[k]);
        }
      }
    }
    state.set(node, rec);
    out.push(rec);
  });
  return out;
}
export function boundsOf(recs) {
  const min = v3(Infinity, Infinity, Infinity);
  const max = v3(-Infinity, -Infinity, -Infinity);
  for (const r of recs) {
    if (!r.min || r.node.shape?.visible === false) continue;
    for (const k of ['x', 'y', 'z']) {
      min[k] = Math.min(min[k], r.min[k]);
      max[k] = Math.max(max[k], r.max[k]);
    }
  }
  return { min, max };
}
