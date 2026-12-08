// Faces that can never be seen, so need not be drawn or painted.
//
// A face with no texture layout is not drawn, and the player then sees into the box from that side. So a face
// is only left out when every bit of it is covered by parts that can never move away from it:
//   - cover only counts from parts in the same rigid group: parts hung from the same bone with no bone or
//     loose shape between them. A cannon on its swivel does not cover the hull behind it; the hull's own
//     plates cover one another.
//   - every texel of the face is tested, and its edges as well, not a sample. The test points sit 0.1 off the
//     face and cover counts to within 0.1, so nothing wider than a tenth of a texel can show through.
// exposedFaces() then checks the result against a posed model (a clip at a frame): nothing left out may show.
import { qrot } from './blocky.mjs';
import { solids } from './joints.mjs';

const FACE = {
  front: { n: 'z', s: 1, u: 'x', v: 'y' },
  back: { n: 'z', s: -1, u: 'x', v: 'y' },
  right: { n: 'x', s: 1, u: 'z', v: 'y' },
  left: { n: 'x', s: -1, u: 'z', v: 'y' },
  top: { n: 'y', s: 1, u: 'x', v: 'z' },
  bottom: { n: 'y', s: -1, u: 'x', v: 'z' },
};
const sgn = (v) => (v < 0 ? -1 : 1);

/** A box as centre, world axes, half sizes, and the sign of its stretch along each axis (a mirrored part has one negative). */
const boxOf = (name, centre, rot, size, stretch) => ({
  name,
  c: centre,
  a: { x: qrot(rot, { x: 1, y: 0, z: 0 }), y: qrot(rot, { x: 0, y: 1, z: 0 }), z: qrot(rot, { x: 0, y: 0, z: 1 }) },
  size: { x: size[0], y: size[1], z: size[2] },
  k: { x: Math.abs(stretch.x), y: Math.abs(stretch.y), z: Math.abs(stretch.z) },
  sign: { x: sgn(stretch.x), y: sgn(stretch.y), z: sgn(stretch.z) },
});
const half = (b, ax) => (b.size[ax] * b.k[ax]) / 2;
const inside = (b, p, grow = 0.1) => {
  const d = { x: p.x - b.c.x, y: p.y - b.c.y, z: p.z - b.c.z };
  for (const ax of ['x', 'y', 'z']) if (Math.abs(d.x * b.a[ax].x + d.y * b.a[ax].y + d.z * b.a[ax].z) > half(b, ax) + grow) return false;
  return true;
};
const reach = (b) => Math.hypot(half(b, 'x'), half(b, 'y'), half(b, 'z'));

/** Points just outside one face of a box: the middle of every texel, and points along its four edges. */
function* samples(b, face, lift = 0.1) {
  const f = FACE[face];
  const nu = b.size[f.u];
  const nv = b.size[f.v];
  const at = (i, j) => {
    // i, j in texels from the face's corner; the stretch (and a mirror's sign) scales each axis.
    const l = { x: 0, y: 0, z: 0 };
    l[f.u] = (i - nu / 2) * b.k[f.u] * b.sign[f.u];
    l[f.v] = (j - nv / 2) * b.k[f.v] * b.sign[f.v];
    l[f.n] = (half(b, f.n) + lift) * f.s * b.sign[f.n];
    return {
      x: b.c.x + b.a.x.x * l.x + b.a.y.x * l.y + b.a.z.x * l.z,
      y: b.c.y + b.a.x.y * l.x + b.a.y.y * l.y + b.a.z.y * l.z,
      z: b.c.z + b.a.x.z * l.x + b.a.y.z * l.y + b.a.z.z * l.z,
    };
  };
  for (let j = 0; j < nv; j++) for (let i = 0; i < nu; i++) yield at(i + 0.5, j + 0.5);
  const e = 0.06;
  for (let i = 0; i < nu; i++) {
    yield at(i + 0.5, e);
    yield at(i + 0.5, nv - e);
  }
  for (let j = 0; j < nv; j++) {
    yield at(e, j + 0.5);
    yield at(nu - e, j + 0.5);
  }
}
/** True when every sample of the face is inside one of `cover`. */
function covered(b, face, cover) {
  const near = cover.filter((o) => Math.hypot(o.c.x - b.c.x, o.c.y - b.c.y, o.c.z - b.c.z) <= reach(o) + reach(b) + 1);
  if (!near.length) return false;
  let last = near[0];
  for (const p of samples(b, face)) {
    if (inside(last, p)) continue;
    const hit = near.find((o) => inside(o, p));
    if (!hit) return false;
    last = hit;
  }
  return true;
}

/**
 * The faces of a rig's boxes that are always covered. `loose` matches shapes that are keyed or hidden on their
 * own: such a shape starts a rigid group of its own, as a bone does. Returns Map(node name -> Set of face names).
 */
export function hiddenFaces(rig, { loose = /^$/ } = {}) {
  const groupOf = (n) => {
    if (loose.test(n.name)) return n;
    for (let m = n.parent; m; m = m.parent) if (m.type === 'none' || loose.test(m.name)) return m;
    return null;
  };
  const boxes = [...rig.nodes.values()].filter((n) => n.type === 'box').map((n) => ({ ...boxOf(n.name, n.world.centre, n.world.rot, n.size, n.stretch), group: groupOf(n) }));
  const out = new Map();
  for (const b of boxes) {
    const cover = boxes.filter((o) => o !== b && o.group === b.group);
    for (const face of Object.keys(FACE)) {
      if (!covered(b, face, cover)) continue;
      if (!out.has(b.name)) out.set(b.name, new Set());
      out.get(b.name).add(face);
    }
  }
  return out;
}

/**
 * Checks hidden faces against a model as posed by `opts` ({ anim, frame }, as for pose()): returns the
 * 'node.face' of every hidden face that is not covered all over in that pose (it should return nothing).
 */
export function exposedFaces(model, hidden, opts = {}) {
  const nodes = new Map();
  const walk = (list) => {
    for (const n of list) {
      nodes.set(n.name, n);
      if (n.children) walk(n.children);
    }
  };
  walk(model.nodes);
  const posed = solids(model, opts)
    .filter((p) => p.type === 'box')
    .map((p) => {
      const sh = nodes.get(p.name).shape;
      return boxOf(p.name, p.centre, p.rot, [sh.settings.size.x, sh.settings.size.y, sh.settings.size.z], sh.stretch);
    });
  const byName = new Map(posed.map((b) => [b.name, b]));
  const bad = [];
  for (const [name, faces] of hidden) {
    const b = byName.get(name);
    if (!b) continue;
    const cover = posed.filter((o) => o !== b);
    for (const face of faces) if (!covered(b, face, cover)) bad.push(`${name}.${face}`);
  }
  return bad;
}
