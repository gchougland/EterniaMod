// Where every painted rectangle sits on the model.
//
// A "surface" is one rectangle of the texture sheet with every face that is drawn from it: one face of one
// box, or the same face of every copy of a part, its mirror image, and its opposite face when they share.
// For each surface this works out, texel by texel and from the rest pose:
//   height   how high the texel is on its face (+1 top .. -1 bottom), so light can be painted from above
//   facing   whether the face looks up, sideways or down
//   ao       how closed in the texel is by other parts (contact shadow)
// Where the faces that share a rectangle disagree (a part reused at several angles), the answers are averaged,
// so such a rectangle is lit neutrally, which is all that can be painted on it.
import { qrot, qinv } from '../blocky.mjs';

const AX = { '+X': [1, 0, 0], '-X': [-1, 0, 0], '+Y': [0, 1, 0], '-Y': [0, -1, 0], '+Z': [0, 0, 1], '-Z': [0, 0, -1] };
const NORMAL = { front: [0, 0, 1], back: [0, 0, -1], right: [1, 0, 0], left: [-1, 0, 0], top: [0, 1, 0], bottom: [0, -1, 0] };
const sgn = (v) => (v < 0 ? -1 : 1);

/**
 * Which moving assembly a part belongs to. A part takes contact shadow only from the 'body' and from its own
 * assembly, so a shadow is not painted on a thing by something that will move away from it (a door, a lid, a pile
 * that is thrown). The default puts everything in the body. Give surfacesOf an `assemblyOf(node)` of your own for a
 * model with such parts, for example:
 *   (node) => { for (let n = node; n; n = n.parent) if (n.name === 'Lid') return 'lid'; return 'body'; }
 */
const allBody = () => 'body';

/** Every box of the rig as an oriented box that can be asked "is this point inside you?". */
function occluders(rig, assemblyOf) {
  const boxes = [];
  for (const n of rig.nodes.values()) {
    if (n.type !== 'box') continue;
    const inv = qinv(n.world.rot);
    const ex = qrot(n.world.rot, { x: 1, y: 0, z: 0 });
    const ey = qrot(n.world.rot, { x: 0, y: 1, z: 0 });
    const ez = qrot(n.world.rot, { x: 0, y: 0, z: 1 });
    const h = [(n.size[0] * Math.abs(n.stretch.x)) / 2, (n.size[1] * Math.abs(n.stretch.y)) / 2, (n.size[2] * Math.abs(n.stretch.z)) / 2];
    const c = n.world.centre;
    const r = Math.abs(ex.x) * h[0] + Math.abs(ey.x) * h[1] + Math.abs(ez.x) * h[2];
    const s = Math.abs(ex.y) * h[0] + Math.abs(ey.y) * h[1] + Math.abs(ez.y) * h[2];
    const t = Math.abs(ex.z) * h[0] + Math.abs(ey.z) * h[1] + Math.abs(ez.z) * h[2];
    boxes.push({ node: n, assembly: assemblyOf(n), c, ex, ey, ez, h, inv, min: [c.x - r, c.y - s, c.z - t], max: [c.x + r, c.y + s, c.z + t] });
  }
  return boxes;
}
const inside = (b, x, y, z, grow = 0) => {
  const dx = x - b.c.x;
  const dy = y - b.c.y;
  const dz = z - b.c.z;
  return (
    Math.abs(dx * b.ex.x + dy * b.ex.y + dz * b.ex.z) <= b.h[0] + grow &&
    Math.abs(dx * b.ey.x + dy * b.ey.y + dz * b.ey.z) <= b.h[1] + grow &&
    Math.abs(dx * b.ez.x + dy * b.ez.y + dz * b.ez.z) <= b.h[2] + grow
  );
};

/** A coarse grid over the boxes, so a point is only tested against boxes near it. */
function gridOf(boxes, cell = 24) {
  const map = new Map();
  const key = (i, j, k) => `${i},${j},${k}`;
  boxes.forEach((b, index) => {
    for (let i = Math.floor(b.min[0] / cell); i <= Math.floor(b.max[0] / cell); i++)
      for (let j = Math.floor(b.min[1] / cell); j <= Math.floor(b.max[1] / cell); j++)
        for (let k = Math.floor(b.min[2] / cell); k <= Math.floor(b.max[2] / cell); k++) {
          const id = key(i, j, k);
          if (!map.has(id)) map.set(id, []);
          map.get(id).push(index);
        }
  });
  return (x, y, z) => map.get(key(Math.floor(x / cell), Math.floor(y / cell), Math.floor(z / cell))) || [];
}

/**
 * Boxes of another model (as joints.mjs solids() gives them) as things that shade and cover this rig's
 * parts without being painted: the body an outfit is worn on, the hull an attachment sits in.
 */
export function occludersFromSolids(solids) {
  return solids
    .filter((p) => p.type === 'box')
    .map((p) => {
      const [ex, ey, ez] = Array.isArray(p.axes) ? p.axes : [p.axes.x, p.axes.y, p.axes.z];
      const h = Array.isArray(p.half) ? p.half : [p.half.x, p.half.y, p.half.z];
      const c = p.centre;
      const r = Math.abs(ex.x) * h[0] + Math.abs(ey.x) * h[1] + Math.abs(ez.x) * h[2];
      const t = Math.abs(ex.y) * h[0] + Math.abs(ey.y) * h[1] + Math.abs(ez.y) * h[2];
      const u = Math.abs(ex.z) * h[0] + Math.abs(ey.z) * h[1] + Math.abs(ez.z) * h[2];
      return { node: null, name: p.name, assembly: 'body', c, ex, ey, ez, h, min: [c.x - r, c.y - t, c.z - u], max: [c.x + r, c.y + t, c.z + u] };
    });
}

/**
 * The surfaces of a rig that has been unwrapped. `ao: false` skips the contact shadows (the slow part).
 * `context` is extra boxes that shade the rig (see occludersFromSolids). `assemblyOf(node)` names the moving
 * assembly a part belongs to (see allBody above).
 * Each surface: { island, key, x, y, w, h, faces, quad, fullbright, users, facing, up, height, ao, hidden }.
 */
export function surfacesOf(rig, { ao = true, context = [], assemblyOf = allBody } = {}) {
  const boxes = [...occluders(rig, assemblyOf), ...context];
  const near = gridOf(boxes);
  const byNode = new Map(boxes.filter((b) => b.node).map((b) => [b.node, b]));
  const surfaces = [];

  for (const isl of rig.sheet.islands) {
    // Faces that share a placement share a rectangle.
    const groups = new Map();
    for (const [face, pl] of Object.entries(isl.layout.faces)) {
      if (!groups.has(pl)) groups.set(pl, []);
      groups.get(pl).push(face);
    }
    for (const [pl, faces] of groups) {
      const [rx, ry, w, h] = pl.rect;
      const s = {
        island: isl,
        key: `${isl.key}:${faces.join('+')}`,
        x: isl.x + rx,
        y: isl.y + ry,
        w,
        h,
        faces,
        quad: !!isl.quad,
        fullbright: isl.fullbright,
        users: [],
        height: new Float32Array(w * h),
        ao: new Float32Array(w * h),
        hidden: new Float32Array(w * h),
        facing: 0,
        up: [0, 0],
      };
      for (const name of isl.users) {
        const n = rig.nodes.get(name);
        for (const face of faces) {
          if (rig.hidden?.get(name)?.has(face)) continue; // never drawn, so it has no say in how the rectangle is lit
          if (s.quad) {
            const N = AX[n.normal];
            s.users.push({ node: n, face, normal: qrot(n.world.rot, { x: N[0] * sgn(n.stretch.x), y: N[1] * sgn(n.stretch.y), z: N[2] * sgn(n.stretch.z) }), at: null });
            continue;
          }
          const A = AX[pl.au];
          const B = AX[pl.av];
          const N = NORMAL[face];
          const half = [n.size[0] / 2, n.size[1] / 2, n.size[2] / 2];
          const depth = Math.abs(N[0]) * half[0] + Math.abs(N[1]) * half[1] + Math.abs(N[2]) * half[2];
          const st = n.stretch;
          const c = n.world.centre;
          // The world position of the point (i, j) of the rectangle, in texels from its top-left corner.
          const at = (i, j, lift = 0) => {
            const a = i - w / 2;
            const b = j - h / 2;
            const d = depth + lift;
            const p = qrot(n.world.rot, { x: (A[0] * a + B[0] * b + N[0] * d) * st.x, y: (A[1] * a + B[1] * b + N[1] * d) * st.y, z: (A[2] * a + B[2] * b + N[2] * d) * st.z });
            return { x: c.x + p.x, y: c.y + p.y, z: c.z + p.z };
          };
          const normal = qrot(n.world.rot, { x: N[0] * sgn(st.x), y: N[1] * sgn(st.y), z: N[2] * sgn(st.z) });
          s.users.push({ node: n, face, normal, at, box: byNode.get(n) });
        }
      }
      if (s.users.length) surfaces.push(s);
    }
  }

  const hitAt = (u, x, y, z) => {
    for (const index of near(x, y, z)) {
      const b = boxes[index];
      if (b === u.box) continue;
      if (b.assembly !== 'body' && b.assembly !== u.box.assembly) continue;
      if (inside(b, x, y, z)) return true;
    }
    return false;
  };

  for (const s of surfaces) {
    if (s.quad) {
      s.facing = s.users.reduce((t, u) => t + u.normal.y, 0) / s.users.length;
      continue;
    }
    // How much of each face shows at all: a face buried in another part should not decide how its rectangle is lit.
    for (const u of s.users) {
      let open = 0;
      let all = 0;
      for (let b = 0.5; b < 5; b++) for (let a = 0.5; a < 5; a++) {
        const p = u.at((a / 5) * s.w, (b / 5) * s.h, 0.75);
        all++;
        if (!hitAt(u, p.x, p.y, p.z)) open++;
      }
      u.open = open / all;
      u.weight = Math.max(0.04, u.open) * (u.normal.y < -0.5 ? 0.6 : 1);
    }
    const total = s.users.reduce((t, u) => t + u.weight, 0);
    let fx = 0;
    let fy = 0;
    let facing = 0;
    const spans = [];
    for (const u of s.users) {
      const k = u.weight / total;
      const o = u.at(s.w / 2, s.h / 2);
      fx += (u.at(s.w / 2 + 1, s.h / 2).y - o.y) * k;
      fy += (u.at(s.w / 2, s.h / 2 + 1).y - o.y) * k;
      facing += u.normal.y * k;
      const ys = [u.at(0, 0).y, u.at(s.w, 0).y, u.at(0, s.h).y, u.at(s.w, s.h).y];
      spans.push({ mid: (Math.max(...ys) + Math.min(...ys)) / 2, half: (Math.max(...ys) - Math.min(...ys)) / 2 });
    }
    s.up = [fx, fy]; // on the sheet: the direction in which the model gets higher (zero for a level face)
    s.facing = facing; // +1 looks up, 0 sideways, -1 down
    for (let j = 0; j < s.h; j++) for (let i = 0; i < s.w; i++) {
      let hsum = 0;
      s.users.forEach((u, k) => {
        if (spans[k].half < 0.5) return;
        hsum += ((u.at(i + 0.5, j + 0.5).y - spans[k].mid) / spans[k].half) * (u.weight / total);
      });
      s.height[j * s.w + i] = hsum;
    }
    if (!ao) continue;
    // Contact shadow: probe a little way out from the face, straight and to each side, and count what is in the way.
    const sample = s.users.length <= 8 ? s.users : s.users.filter((_, k) => k % Math.ceil(s.users.length / 8) === 0);
    const sum = sample.reduce((t, u) => t + u.weight, 0);
    const raw = new Float32Array(s.w * s.h);
    for (const u of sample) {
      const k = u.weight / sum;
      // Two directions along the face, as world steps of one texel.
      const o = u.at(s.w / 2, s.h / 2);
      const e1 = u.at(s.w / 2 + 1, s.h / 2);
      const e2 = u.at(s.w / 2, s.h / 2 + 1);
      const t1 = { x: e1.x - o.x, y: e1.y - o.y, z: e1.z - o.z };
      const t2 = { x: e2.x - o.x, y: e2.y - o.y, z: e2.z - o.z };
      const n = u.normal;
      const probes = [];
      for (const [d, r, wgt] of [[2, 3, 1.2], [5.5, 6, 0.8]]) {
        for (const [a, b] of [[0, 0], [1, 0], [-1, 0], [0, 1], [0, -1]]) probes.push([n.x * d + (t1.x * a + t2.x * b) * r, n.y * d + (t1.y * a + t2.y * b) * r, n.z * d + (t1.z * a + t2.z * b) * r, wgt]);
      }
      const full = probes.reduce((t, p) => t + p[3], 0);
      for (let j = 0; j < s.h; j++) for (let i = 0; i < s.w; i++) {
        const p = u.at(i + 0.5, j + 0.5);
        const idx = j * s.w + i;
        if (hitAt(u, p.x + n.x * 0.6, p.y + n.y * 0.6, p.z + n.z * 0.6)) {
          s.hidden[idx] += k;
          raw[idx] += 0.5 * k;
          continue;
        }
        let got = 0;
        for (const q of probes) if (hitAt(u, p.x + q[0], p.y + q[1], p.z + q[2])) got += q[3];
        raw[idx] += (got / full) * k;
      }
    }
    // Soften it: a shadow is brushed on, not stepped.
    for (let j = 0; j < s.h; j++) for (let i = 0; i < s.w; i++) {
      let t = 0;
      let c = 0;
      for (let b = -1; b <= 1; b++) for (let a = -1; a <= 1; a++) {
        const x = i + a;
        const y = j + b;
        if (x < 0 || y < 0 || x >= s.w || y >= s.h) continue;
        const wgt = a === 0 && b === 0 ? 2 : 1;
        t += raw[y * s.w + x] * wgt;
        c += wgt;
      }
      s.ao[j * s.w + i] = t / c;
    }
  }
  return surfaces;
}
