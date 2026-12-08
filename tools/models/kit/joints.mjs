// How parts meet. Three checks, all run on the model as written (at rest, or posed by a clip):
//
//   open joints     a part that is not properly joined to the rest of the model. It floats, or it only
//                   touches its neighbour along an edge: a part hinged on the middle of an end face and then
//                   turned leaves a wedge of daylight on the outside of the bend.
//   loose contacts  a tilted part that touches a neighbour without being joined to it (the same wedge, on a
//                   part that is held somewhere else as well). A list to look through, not a verdict.
//   shared planes   two faces on one plane, looking the same way, that overlap where they can be seen.
//                   They flicker in game.
//
// Two boxes count as joined when
//   - one has its centre inside the other, or
//   - a face of one is covered all over by the other (it is buried in it or lies flat on it), or
//   - a face of one is covered all over by several boxes, of which the other covers a fair share, or
//   - a face of each lie flat against one another over a fair area.
// Touching along an edge, or overlapping at a corner, does not count: that is the wedge.
import { pose, qrot, vsub, v3 } from './blocky.mjs';

const AXES = ['x', 'y', 'z'];
const dot = (a, b) => a.x * b.x + a.y * b.y + a.z * b.z;
const along = (o, a, s) => ({ x: o.x + a.x * s, y: o.y + a.y * s, z: o.z + a.z * s });

/** Every box and quad of a model as { name, type, centre, rot, half, axes, reach }. `opts` are passed to pose(). */
export function solids(model, opts = {}) {
  return pose(model, opts)
    .filter((r) => r.half)
    .map((r) => ({
      name: r.node.name,
      type: r.node.shape.type,
      centre: r.centre,
      rot: r.rot,
      half: r.half,
      axes: { x: qrot(r.rot, v3(1, 0, 0)), y: qrot(r.rot, v3(0, 1, 0)), z: qrot(r.rot, v3(0, 0, 1)) },
      reach: Math.hypot(r.half.x, r.half.y, r.half.z),
    }));
}

/** How far outside box `b` the point is; 0 when it is inside or on the surface. */
function outside(b, p) {
  const d = vsub(p, b.centre);
  return Math.max(Math.abs(dot(d, b.axes.x)) - b.half.x, Math.abs(dot(d, b.axes.y)) - b.half.y, Math.abs(dot(d, b.axes.z)) - b.half.z, 0);
}

/**
 * How far two boxes run into one another: the smallest overlap along any separating axis (the 15 of the
 * separating-axis test). Negative when they are apart.
 */
function penetration(a, b) {
  const A = [a.axes.x, a.axes.y, a.axes.z];
  const B = [b.axes.x, b.axes.y, b.axes.z];
  const ea = [a.half.x, a.half.y, a.half.z];
  const eb = [b.half.x, b.half.y, b.half.z];
  const t = vsub(b.centre, a.centre);
  const cross = (u, v) => ({ x: u.y * v.z - u.z * v.y, y: u.z * v.x - u.x * v.z, z: u.x * v.y - u.y * v.x });
  let least = Infinity;
  const test = (axis) => {
    const len = Math.hypot(axis.x, axis.y, axis.z);
    if (len < 1e-6) return;
    const ra = ea.reduce((s, e, i) => s + e * Math.abs(dot(A[i], axis)), 0);
    const rb = eb.reduce((s, e, i) => s + e * Math.abs(dot(B[i], axis)), 0);
    least = Math.min(least, (ra + rb - Math.abs(dot(t, axis))) / len);
  };
  A.forEach(test);
  B.forEach(test);
  for (const u of A) for (const v of B) test(cross(u, v));
  return least;
}

/** The faces of a box (two for a quad): { id, centre, normal, u, v, hu, hv, corners, points }. */
const GRID = [-1, -0.5, 0, 0.5, 1];
function facesOf(b) {
  const out = [];
  for (const ax of AXES) {
    if (b.type === 'quad' && b.half[ax] !== 0) continue; // a quad only has the two faces across its thin axis
    const [ua, va] = AXES.filter((k) => k !== ax);
    for (const s of [-1, 1]) {
      const centre = along(b.centre, b.axes[ax], s * b.half[ax]);
      const at = (su, sv) => along(along(centre, b.axes[ua], su * b.half[ua]), b.axes[va], sv * b.half[va]);
      const points = [];
      for (const gu of GRID) for (const gv of GRID) points.push(at(gu, gv)); // corners and edges included
      out.push({
        id: `${s < 0 ? '-' : '+'}${ax}`,
        centre,
        normal: along(v3(), b.axes[ax], s),
        u: b.axes[ua],
        v: b.axes[va],
        hu: b.half[ua],
        hv: b.half[va],
        corners: [at(-1, -1), at(1, -1), at(1, 1), at(-1, 1)],
        points,
      });
    }
  }
  return out;
}

/** The convex polygon `poly` ([[x, y], ...]) clipped to the rectangle |x| <= hu, |y| <= hv. */
function clip(poly, hu, hv) {
  let p = poly;
  for (const [k, sign, lim] of [[0, 1, hu], [0, -1, hu], [1, 1, hv], [1, -1, hv]]) {
    const next = [];
    for (let i = 0; i < p.length; i++) {
      const a = p[i];
      const b = p[(i + 1) % p.length];
      const da = lim - sign * a[k];
      const db = lim - sign * b[k];
      if (da >= 0) next.push(a);
      if (da >= 0 !== db >= 0) {
        const t = da / (da - db);
        next.push([a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t]);
      }
    }
    p = next;
    if (p.length < 3) return [];
  }
  return p;
}
const areaOf = (p) => {
  let a = 0;
  for (let i = 0; i < p.length; i++) a += p[i][0] * p[(i + 1) % p.length][1] - p[(i + 1) % p.length][0] * p[i][1];
  return Math.abs(a) / 2;
};
/** Where face `fb` overlaps face `fa`, as a polygon in fa's own (u, v) coordinates. */
const overlap = (fa, fb) => clip(fb.corners.map((c) => [dot(vsub(c, fa.centre), fa.u), dot(vsub(c, fa.centre), fa.v)]), fa.hu, fa.hv);

/** Shared working data for the joint checks: boxes, their faces, who is near whom, and the pair tests. */
function study(parts, context, { eps, flat }) {
  const boxes = [...context.filter((b) => b.type === 'box').map((b) => ({ ...b, fixed: true })), ...parts.filter((b) => b.type === 'box')];
  const faces = boxes.map(facesOf);
  const near = boxes.map((a, i) =>
    boxes
      .map((_, j) => j)
      .filter((j) => {
        if (j === i) return false;
        const d = vsub(boxes[j].centre, a.centre);
        return Math.hypot(d.x, d.y, d.z) <= a.reach + boxes[j].reach + 1;
      }),
  );
  /** How far the best face of box i is from being covered by box j alone. */
  const faceMiss = (i, j) => Math.min(...faces[i].map((f) => Math.max(...f.points.map((p) => outside(boxes[j], p)))));
  /** Why boxes i and j are joined, or null. */
  const seal = (i, j) => {
    if (outside(boxes[j], boxes[i].centre) <= eps / 5 || outside(boxes[i], boxes[j].centre) <= eps / 5) return 'centre inside';
    if (faceMiss(i, j) <= eps || faceMiss(j, i) <= eps) return 'face covered';
    for (const fa of faces[i]) {
      for (const fb of faces[j]) {
        if (dot(fa.normal, fb.normal) > -0.9999 || Math.abs(dot(vsub(fb.centre, fa.centre), fa.normal)) > flat) continue;
        const poly = overlap(fa, fb);
        if (poly.length && areaOf(poly) >= Math.max(4, 0.2 * Math.min(4 * fa.hu * fa.hv, 4 * fb.hu * fb.hv))) return 'flat against';
      }
    }
    return null;
  };
  /** Boxes that between them cover a whole face of box i, each with a fair share of it. */
  const sharers = (i) => {
    const out = new Set();
    for (const f of faces[i]) {
      const count = new Map();
      let covered = true;
      for (const p of f.points) {
        let held = false;
        for (const j of near[i]) {
          if (outside(boxes[j], p) <= eps) {
            held = true;
            count.set(j, (count.get(j) ?? 0) + 1);
          }
        }
        if (!held) {
          covered = false;
          break;
        }
      }
      if (covered) for (const [j, n] of count) if (n >= f.points.length / 4) out.add(j);
    }
    return out;
  };
  /** How many face points of each box lie inside the other: how far the two run into one another. */
  const depth = (i, j) => {
    let n = 0;
    for (const f of faces[i]) for (const p of f.points) if (outside(boxes[j], p) <= eps) n++;
    for (const f of faces[j]) for (const p of f.points) if (outside(boxes[i], p) <= eps) n++;
    return n;
  };
  const touches = (i, j) => depth(i, j) > 0;
  return { boxes, faces, near, faceMiss, seal, sharers, touches, depth };
}

/**
 * Parts that are not joined to the anchored body.
 *   parts    solids() of the model being checked
 *   context  solids it may also be joined to (the rig an attachment is worn on); always anchored
 *   anchor   name of a part that is the body (used when there is no context)
 *   declared [[a, b], ...] pairs the model declares as joined (Rig.declaredJoints())
 *   eps      slack for "on the surface"
 *   flat     how far apart two faces may be and still lie flat against one another
 *   reach    how far a quad's corners may stand off the nearest box (decals sit a hair proud on purpose)
 *   onJoin   (a, b, why) => void, called for every joint found: for finding out why something passes
 * Returns [{ name, miss, near }]: `miss` is how far the part's best face is from being covered by an
 * anchored part, `near` the one it comes closest to.
 */
export function openJoints(parts, { context = [], anchor = null, declared = [], eps = 0.05, flat = 0.3, reach = 2, onJoin = null } = {}) {
  const s = study(parts, context, { eps, flat });
  const { boxes } = s;
  const group = boxes.map((_, i) => i);
  const find = (i) => (group[i] === i ? i : (group[i] = find(group[i])));
  const join = (i, j, why) => {
    if (onJoin) onJoin(boxes[i].name, boxes[j].name, why);
    if (find(i) !== find(j)) group[find(i)] = find(j);
  };
  boxes.forEach((b, i) => {
    for (const j of s.near[i]) {
      if (j < i || (b.fixed && boxes[j].fixed)) continue;
      const why = s.seal(i, j);
      if (why) join(i, j, why);
    }
    for (const j of s.sharers(i)) if (!(b.fixed && boxes[j].fixed)) join(i, j, 'face covered between several');
  });
  // Joints declared in the model (a blade hung by its top edge, a pin through a plate): accepted when the two
  // run at least a unit into one another.
  const isQuad = (name) => parts.some((p) => p.name === name && p.type === 'quad');
  for (const [a, b] of declared) {
    if (isQuad(a)) continue; // a plane's declared joint is checked with the planes, below
    const i = boxes.findIndex((x) => x.name === a);
    const j = boxes.findIndex((x) => x.name === b);
    if (i < 0 || j < 0) throw new Error(`declared joint ${a} / ${b}: no such part`);
    if (penetration(boxes[i], boxes[j]) >= 1) join(i, j, 'declared');
  }
  const anchored = new Set();
  boxes.forEach((b, i) => {
    if (b.fixed || b.name === anchor) anchored.add(find(i));
  });
  if (!anchored.size) throw new Error(`openJoints: no anchor (looked for "${anchor}")`);
  const out = [];
  boxes.forEach((b, i) => {
    if (anchored.has(find(i))) return;
    let miss = Infinity;
    let near = null;
    boxes.forEach((o, j) => {
      if (!anchored.has(find(j))) return;
      const m = Math.min(s.faceMiss(i, j), s.faceMiss(j, i));
      if (m < miss) {
        miss = m;
        near = o.name;
      }
    });
    out.push({ name: b.name, miss, near });
  });
  // Quads are decals and planes. A decal lies on, or a hair off, some box; a plane that stands out from the
  // model (a bow, a fin, a flag) is fixed along one edge. Either way at least two of its corners are on a box.
  for (const q of parts.filter((b) => b.type === 'quad')) {
    // A plane declared as joined to a box (a blade's edge standing in its thick part) passes when it really
    // does run through that box.
    const through = declared.some(([a, b]) => {
      if (a !== q.name) return false;
      const o = boxes.find((x) => x.name === b);
      if (!o) throw new Error(`declared joint ${a} / ${b}: no such part`);
      return facesOf(q)[0].points.some((p) => outside(o, p) === 0);
    });
    if (through) continue;
    // Each corner's distance to the nearest box; the second smallest is what the weaker of its two best corners needs.
    const gaps = facesOf(q)[0].corners.map((c) => {
      let best = { d: Infinity, name: null };
      for (const o of boxes) {
        const d = outside(o, c);
        if (d < best.d) best = { d, name: o.name };
      }
      return best;
    });
    gaps.sort((x, y) => x.d - y.d);
    if (gaps[1].d > reach) out.push({ name: q.name, miss: gaps[1].d, near: gaps[1].name, quad: true });
  }
  return out;
}

/**
 * Tilted parts that touch a neighbour without being joined to it. Most are the wedge left by turning a part
 * about the middle of its end; some are two parts that merely cross. Returns [{ a, b, miss }].
 */
export function looseContacts(parts, { context = [], eps = 0.05, flat = 0.3 } = {}) {
  const s = study(parts, context, { eps, flat });
  const { boxes } = s;
  const square = (b) => AXES.every((k) => Math.max(Math.abs(b.axes[k].x), Math.abs(b.axes[k].y), Math.abs(b.axes[k].z)) > 0.99999);
  const out = [];
  const seen = new Set();
  boxes.forEach((b, i) => {
    if (b.fixed || square(b)) return;
    const shared = s.sharers(i);
    for (const j of s.near[i]) {
      const key = i < j ? `${i},${j}` : `${j},${i}`;
      if (seen.has(key) || !s.touches(i, j) || s.seal(i, j) || shared.has(j) || s.sharers(j).has(i)) continue;
      seen.add(key);
      out.push({ a: b.name, b: boxes[j].name, miss: Math.min(s.faceMiss(i, j), s.faceMiss(j, i)) });
    }
  });
  return out;
}

/** Whether a point lies in a convex polygon given as [[u, v], ...] in order, either way round. */
function inPolygon(poly, u, v) {
  let way = 0;
  for (let k = 0; k < poly.length; k++) {
    const [ax, ay] = poly[k];
    const [bx, by] = poly[(k + 1) % poly.length];
    const side = (bx - ax) * (v - ay) - (by - ay) * (u - ax);
    if (Math.abs(side) < 1e-9) continue;
    if (way && Math.sign(side) !== way) return false;
    way = Math.sign(side);
  }
  return true;
}
/**
 * How much of an overlap can be seen, in square units: `poly` is the overlap in a face's own (u, v), and what
 * a box of `cover` hides is taken off it. Measured on a grid over the whole overlap: cells of at most a unit, at
 * least six across, and a whole number of them each way, so an overlap that is a rectangle square to the face
 * comes out exact. A cell counts when its middle is in the overlap and the point 0.05 off the face there is
 * inside no covering box.
 */
function seenArea(poly, face, cover) {
  const us = poly.map((p) => p[0]);
  const vs = poly.map((p) => p[1]);
  const [u0, u1, v0, v1] = [Math.min(...us), Math.max(...us), Math.min(...vs), Math.max(...vs)];
  if (!(u1 > u0) || !(v1 > v0)) return 0;
  const cells = (span) => Math.min(512, Math.max(6, Math.ceil(span - 1e-9)));
  const [nu, nv] = [cells(u1 - u0), cells(v1 - v0)];
  const [du, dv] = [(u1 - u0) / nu, (v1 - v0) / nv];
  const at = (u, v, off) => along(along(along(face.centre, face.u, u), face.v, v), face.normal, off);
  // Only a box that reaches the overlap can hide any of it.
  const mid = at((u0 + u1) / 2, (v0 + v1) / 2, 0);
  const radius = Math.hypot(u1 - u0, v1 - v0) / 2 + 0.05;
  const near = cover.filter((o) => {
    const d = vsub(o.centre, mid);
    return Math.hypot(d.x, d.y, d.z) <= o.reach + radius;
  });
  let seen = 0;
  for (let i = 0; i < nu; i++) {
    for (let j = 0; j < nv; j++) {
      const u = u0 + (i + 0.5) * du;
      const v = v0 + (j + 0.5) * dv;
      if (!inPolygon(poly, u, v)) continue;
      const probe = at(u, v, 0.05);
      if (!near.some((o) => outside(o, probe) === 0)) seen++;
    }
  }
  return seen * du * dv;
}

/**
 * Pairs of faces on one plane, looking the same way, that overlap where nothing else covers them. `context`
 * solids take part too (an attachment against the rig it is worn on); pairs wholly inside the context are not
 * reported. Returns [{ a, b, area }] with a and b as "Name +y" and `area` the part of the overlap that can be
 * seen, in square units; a pair with no more than `minArea` of it showing is not reported.
 *
 * What can be seen is measured over the whole overlap. Until 2026-11-23 it was judged at one point, the middle
 * of the overlap, and a pair whose middle is covered was taken for hidden. The end of the Feastmaster's
 * forearm is covered in the middle by his upper arm and shows all round it, so the end of an outfit's sleeve
 * lying flush on it passed (186 square units on each arm), and Gibson saw it flicker.
 */
export function sharedPlanes(parts, { context = [], minArea = 1, tolerance = 0.02 } = {}) {
  const all = [...parts.map((b) => ({ ...b, own: true })), ...context.map((b) => ({ ...b, own: false }))];
  const faces = all.map(facesOf);
  const blockers = all.filter((b) => b.type === 'box');
  const out = [];
  for (let i = 0; i < all.length; i++) {
    for (let j = i + 1; j < all.length; j++) {
      if (!all[i].own && !all[j].own) continue;
      const d = vsub(all[j].centre, all[i].centre);
      if (Math.hypot(d.x, d.y, d.z) > all[i].reach + all[j].reach) continue;
      for (const fa of faces[i]) {
        for (const fb of faces[j]) {
          if (dot(fa.normal, fb.normal) < 0.9999) continue;
          if (Math.abs(dot(vsub(fb.centre, fa.centre), fa.normal)) > tolerance) continue;
          const poly = overlap(fa, fb);
          if (!poly.length || areaOf(poly) <= minArea) continue;
          // What a third box hides does not flicker: only what is left of the overlap counts.
          const area = seenArea(poly, fa, blockers.filter((o) => o !== all[i] && o !== all[j]));
          if (area <= minArea) continue;
          out.push({ a: `${all[i].name} ${fa.id}`, b: `${all[j].name} ${fb.id}`, area });
        }
      }
    }
  }
  return out;
}
