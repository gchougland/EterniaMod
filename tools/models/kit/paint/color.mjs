// Colour for painting: everything is worked out in CIE Lab, where a step in L* is an even step in lightness
// (Hytale's style rules are written in L*), and turned into sRGB at the end.

const lin = (c) => (c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4);
const gam = (c) => (c <= 0.0031308 ? 12.92 * c : 1.055 * c ** (1 / 2.4) - 0.055);
const E = 216 / 24389;
const K = 24389 / 27;
const f = (t) => (t > E ? Math.cbrt(t) : (K * t + 16) / 116);
const fi = (t) => (t ** 3 > E ? t ** 3 : (116 * t - 16) / K);
const WX = 0.95047;
const WZ = 1.08883;

/** sRGB 0..255 -> { L, a, b }. */
export function rgb2lab(r, g, b) {
  const R = lin(r / 255);
  const G = lin(g / 255);
  const B = lin(b / 255);
  const fx = f((0.4124564 * R + 0.3575761 * G + 0.1804375 * B) / WX);
  const fy = f(0.2126729 * R + 0.7151522 * G + 0.072175 * B);
  const fz = f((0.0193339 * R + 0.119192 * G + 0.9503041 * B) / WZ);
  return { L: 116 * fy - 16, a: 500 * (fx - fy), b: 200 * (fy - fz) };
}

/** Lab -> sRGB 0..255, clipped into gamut. */
export function lab2rgb(L, a, b) {
  const fy = (L + 16) / 116;
  const X = fi(fy + a / 500) * WX;
  const Y = fi(fy);
  const Z = fi(fy - b / 200) * WZ;
  const R = 3.2404542 * X - 1.5371385 * Y - 0.4985314 * Z;
  const G = -0.969266 * X + 1.8760108 * Y + 0.041556 * Z;
  const B = 0.0556434 * X - 0.2040259 * Y + 1.0572252 * Z;
  const out = (v) => Math.max(0, Math.min(255, Math.round(gam(Math.max(0, Math.min(1, v))) * 255)));
  return [out(R), out(G), out(B)];
}

/** '#rrggbb' -> Lab. */
export function hexLab(h) {
  return rgb2lab(parseInt(h.slice(1, 3), 16), parseInt(h.slice(3, 5), 16), parseInt(h.slice(5, 7), 16));
}
/** Lightness, chroma and hue (degrees) -> Lab. */
export function lch(L, C, hDeg) {
  const r = (hDeg * Math.PI) / 180;
  return { L, a: C * Math.cos(r), b: C * Math.sin(r) };
}
export const mixLab = (p, q, t) => ({ L: p.L + (q.L - p.L) * t, a: p.a + (q.a - p.a) * t, b: p.b + (q.b - p.b) * t });

const COOL = (290 * Math.PI) / 180; // where shadows lean: blue-purple
const WARM = (82 * Math.PI) / 180; // where highlights lean: warm yellow
/**
 * A colour made lighter or darker by dL (in L*), the way vanilla paints it: shadows turn towards blue-purple and
 * keep their saturation, they are never greyed or mixed with black; highlights turn a little warm and pale.
 */
export function shade(c, dL) {
  if (!dL) return c;
  const t = Math.max(-1, Math.min(1, dL / 30));
  const C = Math.hypot(c.a, c.b);
  let h = Math.atan2(c.b, c.a);
  const target = t < 0 ? COOL : WARM;
  let d = target - h;
  while (d > Math.PI) d -= 2 * Math.PI;
  while (d < -Math.PI) d += 2 * Math.PI;
  const k = Math.abs(t);
  h += d * (t < 0 ? 0.2 : 0.14) * k;
  const C2 = C * (1 - (t < 0 ? 0.16 : 0.12) * k);
  // Greys have no hue to turn, so they are tinted instead: a little cool in shadow, a little warm in light.
  const tint = (t < 0 ? 3.2 : 1.6) * k * Math.max(0, 1 - C / 22);
  return { L: c.L + dL, a: C2 * Math.cos(h) + tint * Math.cos(target), b: C2 * Math.sin(h) + tint * Math.sin(target) };
}
