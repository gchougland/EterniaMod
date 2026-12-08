// The painting surface.
//
// Every rectangle of the sheet is painted as a "face": a small canvas turned so that its top row is the top of
// the part on the model (for a face that stands upright), whatever way the rectangle lies on the sheet. A face
// holds, per texel, a base colour (the material) and a lightness offset in L* (grooves, rivets, grain, and then
// the light). Colour and light stay apart until the end, so a shadow is always the material's own colour turned
// darker and cooler, never grey laid over it.
import { shade, mixLab, lab2rgb } from './color.mjs';
import { hashStr, valueNoise } from './noise.mjs';
import { qrot, qinv } from '../blocky.mjs';

export class Face {
  constructor(surface) {
    const s = surface;
    this.s = s;
    this.key = s.key;
    this.island = s.island;
    this.name = s.island.key;
    this.faces = s.faces;
    this.seed = hashStr(s.key);
    // Which way is up on the sheet decides how the face is turned.
    const [ux, uy] = s.up;
    const steep = Math.hypot(ux, uy);
    this.turn = steep < 0.5 ? 0 : Math.abs(uy) >= Math.abs(ux) ? (uy < 0 ? 0 : 2) : ux > 0 ? 1 : 3;
    this.w = this.turn % 2 ? s.h : s.w;
    this.h = this.turn % 2 ? s.w : s.h;
    this.upright = steep >= 0.5;
    this.kind = s.quad ? 'quad' : steep >= 0.5 ? 'side' : s.facing > 0.4 ? 'top' : s.facing < -0.4 ? 'under' : 'mixed';
    const n = this.w * this.h;
    this.L = new Float32Array(n);
    this.a = new Float32Array(n);
    this.b = new Float32Array(n);
    this.d = new Float32Array(n);
    this.alpha = new Uint8Array(n).fill(255);
    this.lit = !s.fullbright; // glowing parts take no shading
    // Texels painted with a measured ramp's tone (measure.mjs) remember which ramp: 0 is none.
    this.r = null;
    this.ramps = [null];
  }
  /** Notes that texel k now carries colour c: a ramp's tone marks it, any other colour laid on firmly clears the mark. */
  mark(k, c, t = 1) {
    if (t < 0.5) return;
    if (c.ramp) {
      if (!this.r) this.r = new Uint8Array(this.w * this.h);
      let i = this.ramps.indexOf(c.ramp);
      if (i < 0) i = this.ramps.push(c.ramp) - 1;
      this.r[k] = i;
    } else if (this.r) this.r[k] = 0;
  }
  /** Sheet texel (relative to the rectangle) of the face's own texel (p, q). */
  sheet(p, q) {
    const { w: W, h: H } = this.s;
    switch (this.turn) {
      case 1: return [W - 1 - q, p];
      case 2: return [W - 1 - p, H - 1 - q];
      case 3: return [q, H - 1 - p];
      default: return [p, q];
    }
  }
  /** A per-texel field of the surface (height, ao, hidden) read at the face's own texel. */
  field(name, p, q) {
    const [i, j] = this.sheet(p, q);
    return this.s[name][j * this.s.w + i];
  }
  /** World position of the face's texel (p, q) on the first part that uses it. */
  world(p, q) {
    const u = this.s.users[0];
    if (!u.at) return null;
    const [i, j] = this.sheet(p, q);
    return u.at(i + 0.5, j + 0.5);
  }
  inside(p, q) {
    return p >= 0 && q >= 0 && p < this.w && q < this.h;
  }
  /** Which of the part's own axes runs along the face's p ('p') or down its q ('q'): { axis: 'x' | 'y' | 'z', sign }. */
  axisAlong(dir) {
    const u = this.s.users[0];
    if (!u.at) return null;
    const a = this.world(0, 0);
    const b = dir === 'p' ? this.world(1, 0) : this.world(0, 1);
    const d = qrot(qinv(u.node.world.rot), { x: b.x - a.x, y: b.y - a.y, z: b.z - a.z });
    const st = u.node.stretch;
    const v = { x: d.x / st.x, y: d.y / st.y, z: d.z / st.z };
    const axis = Math.abs(v.x) > 0.5 ? 'x' : Math.abs(v.y) > 0.5 ? 'y' : 'z';
    return { axis, sign: v[axis] > 0 ? 1 : -1 };
  }
  /** A filled circle of colour (and an optional lightness offset laid flat over what was there). */
  disc(cx, cy, r, c, t = 1, flat = false) {
    for (let q = Math.floor(cy - r); q <= Math.ceil(cy + r); q++) for (let p = Math.floor(cx - r); p <= Math.ceil(cx + r); p++) {
      if (Math.hypot(p + 0.5 - cx, q + 0.5 - cy) > r) continue;
      this.put(p, q, c, t);
      if (flat && this.inside(p, q)) this.d[q * this.w + p] = 0;
    }
    return this;
  }

  // ---- colour
  fill(c) {
    this.L.fill(c.L);
    this.a.fill(c.a);
    this.b.fill(c.b);
    if (c.ramp || this.r) for (let k = 0; k < this.L.length; k++) this.mark(k, c);
    return this;
  }
  /** Blend the base colour towards `c` by mask(p, q) in 0..1. */
  blend(c, mask) {
    for (let q = 0; q < this.h; q++) for (let p = 0; p < this.w; p++) {
      const m = typeof mask === 'number' ? mask : mask(p, q);
      if (m <= 0) continue;
      const k = q * this.w + p;
      const t = m > 1 ? 1 : m;
      this.L[k] += (c.L - this.L[k]) * t;
      this.a[k] += (c.a - this.a[k]) * t;
      this.b[k] += (c.b - this.b[k]) * t;
      this.mark(k, c, t);
    }
    return this;
  }
  put(p, q, c, t = 1) {
    if (!this.inside(p, q)) return;
    const k = q * this.w + p;
    this.L[k] += (c.L - this.L[k]) * t;
    this.a[k] += (c.a - this.a[k]) * t;
    this.b[k] += (c.b - this.b[k]) * t;
    this.mark(k, c, t);
  }
  /** Colour a block of texels, and optionally reset their lightness offset. */
  block(p0, q0, w, h, c, t = 1, flat = false) {
    for (let q = q0; q < q0 + h; q++) for (let p = p0; p < p0 + w; p++) {
      this.put(p, q, c, t);
      if (flat && this.inside(p, q)) this.d[q * this.w + p] = 0;
    }
    return this;
  }
  cut(p, q) {
    if (this.inside(p, q)) this.alpha[q * this.w + p] = 0;
  }

  // ---- lightness
  /** Add fn(p, q) L* everywhere. */
  tone(fn) {
    for (let q = 0; q < this.h; q++) for (let p = 0; p < this.w; p++) this.d[q * this.w + p] += fn(p, q);
    return this;
  }
  light(p, q, dL) {
    if (this.inside(p, q)) this.d[q * this.w + p] += dL;
  }
  /** Soft brushwork: big gentle patches with a little break-up, never per-texel noise. */
  mottle(amount = 2.2, cell = 9) {
    const big = valueNoise(this.seed ^ 0x51, cell);
    const small = valueNoise(this.seed ^ 0xa3, Math.max(3, cell / 2.4));
    // The colour drifts a little too, as paint does: a brushed surface is many close shades, not one.
    const drift = valueNoise(this.seed ^ 0xc7, cell * 1.7);
    const drift2 = valueNoise(this.seed ^ 0xd9, cell * 1.3);
    for (let q = 0; q < this.h; q++) for (let p = 0; p < this.w; p++) {
      const k = q * this.w + p;
      this.a[k] += (drift(p, q) - 0.5) * 2.6;
      this.b[k] += (drift2(p, q) - 0.5) * 3.6;
    }
    return this.tone((p, q) => (big(p, q) - 0.5) * 2 * amount + (small(p, q) - 0.5) * amount * 0.8);
  }
  /** A one-texel groove across the face (a seam, a gap between boards), with the lit edge of the shape below it. */
  seamH(q, p0 = 0, p1 = this.w, depth = -11, lip = 3) {
    for (let p = p0; p < p1; p++) {
      this.light(p, q, depth);
      this.light(p, q + 1, lip);
    }
    return this;
  }
  /** A one-texel groove down the face. Left and right stay even: only a faint lit edge on its right. */
  seamV(p, q0 = 0, q1 = this.h, depth = -11, lip = 1.5) {
    for (let q = q0; q < q1; q++) {
      this.light(p, q, depth);
      this.light(p + 1, q, lip);
    }
    return this;
  }
  /** A rivet or bolt head: lit from the upper left, with a shadow under its lower right. */
  rivet(p, q, size = 2, strength = 1, metal = null) {
    const n = size;
    for (let b = 0; b < n; b++) for (let a = 0; a < n; a++) {
      const t = (a + b) / Math.max(1, 2 * (n - 1)); // 0 upper left .. 1 lower right
      // A domed head: its corners sink back into the plate.
      const corner = n >= 3 && (a === 0 || a === n - 1) && (b === 0 || b === n - 1);
      if (metal) this.put(p + a, q + b, metal, corner ? 0.35 : 0.9);
      this.light(p + a, q + b, ((corner ? 3 : 10) - 15 * t) * strength);
    }
    for (let a = 1; a <= n; a++) this.light(p + a, q + n, -5 * strength);
    for (let b = 1; b < n; b++) this.light(p + n, q + b, -5 * strength);
    return this;
  }
}

/** Light from above, painted in: the last thing added to every face that is not glowing. */
export function lightPass(f, { strength = 1 } = {}) {
  if (!f.lit || f.kind === 'quad') return;
  const s = f.s;
  // Up-facing faces a little lighter, undersides clearly darker; a slanted face falls between.
  const facing = s.facing >= 0 ? 3 * s.facing : 6.5 * s.facing;
  for (let q = 0; q < f.h; q++) for (let p = 0; p < f.w; p++) {
    let dL = facing;
    dL += 3.3 * f.field('height', p, q); // sides: lighter towards the top of the part
    const ao = f.field('ao', p, q);
    dL -= 16 * ao ** 0.9; // contact shadow
    f.d[q * f.w + p] += dL * strength;
  }
  if (f.kind === 'side') {
    // A light row along the top edge, a dark one along the bottom. Left and right stay neutral: no outline.
    for (let p = 0; p < f.w; p++) {
      f.light(p, 0, 3.6 * strength);
      if (f.h > 5) f.light(p, 1, 1.2 * strength);
      f.light(p, f.h - 1, -2.2 * strength);
      if (f.h > 5) f.light(p, f.h - 2, -0.7 * strength);
    }
  } else if (f.kind === 'top' && f.w > 4 && f.h > 4) {
    // A worn, lit edge all round a face that looks up.
    for (let p = 0; p < f.w; p++) {
      f.light(p, 0, 1.6 * strength);
      f.light(p, f.h - 1, 1.6 * strength);
    }
    for (let q = 1; q < f.h - 1; q++) {
      f.light(0, q, 1.6 * strength);
      f.light(f.w - 1, q, 1.6 * strength);
    }
  }
}

/** Writes painted faces onto a sheet and returns RGBA bytes. Texels no face covers stay clear. */
export function compose(width, height, faces) {
  const px = new Uint8Array(width * height * 4);
  for (const f of faces) {
    for (let q = 0; q < f.h; q++) for (let p = 0; p < f.w; p++) {
      const k = q * f.w + p;
      const [i, j] = f.sheet(p, q);
      const o = ((f.s.y + j) * width + f.s.x + i) * 4;
      let c;
      const rmp = f.r && f.ramps[f.r[k]];
      if (rmp) {
        // A texel on a measured ramp moves along it: the material's own colour at the new lightness, keeping
        // whatever the paint has drifted from the ramp (a board's own tint, brushwork).
        const from = rmp.at(f.L[k]);
        const to = rmp.at(f.L[k] + f.d[k]);
        c = { L: to.L, a: to.a + (f.a[k] - from.a), b: to.b + (f.b[k] - from.b) };
      } else c = shade({ L: f.L[k], a: f.a[k], b: f.b[k] }, f.d[k]);
      // Never pure black or white: vanilla keeps clear of both.
      const [r, g, b] = lab2rgb(Math.max(4.5, Math.min(f.lit ? 91 : 96, c.L)), c.a, c.b);
      px[o] = r;
      px[o + 1] = g;
      px[o + 2] = b;
      px[o + 3] = f.alpha[k];
    }
  }
  return px;
}
export { mixLab };
