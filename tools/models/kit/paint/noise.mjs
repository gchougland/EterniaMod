// Repeatable randomness for painting. Vanilla textures have no per-texel noise: grain comes in soft clusters a few
// texels across. So nothing here is random per texel: every field is smooth, or constant over a cell.

/** A 32-bit hash of a string, for seeds. */
export function hashStr(s) {
  let h = 2166136261;
  for (let i = 0; i < s.length; i++) {
    h ^= s.charCodeAt(i);
    h = Math.imul(h, 16777619);
  }
  return h >>> 0;
}
/** A repeatable random number generator: returns a function giving 0..1. */
export function rng(seed) {
  let a = (typeof seed === 'string' ? hashStr(seed) : seed) >>> 0;
  return () => {
    a = (a + 0x6d2b79f5) >>> 0;
    let t = a;
    t = Math.imul(t ^ (t >>> 15), t | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
  };
}
const hash2 = (seed, x, y) => {
  let h = (seed ^ Math.imul(x, 374761393) ^ Math.imul(y, 668265263)) >>> 0;
  h = Math.imul(h ^ (h >>> 13), 1274126177) >>> 0;
  return ((h ^ (h >>> 16)) >>> 0) / 4294967296;
};
const smooth = (t) => t * t * (3 - 2 * t);

/** Smooth value noise, 0..1, one lattice point every `cell` texels (cell may differ in x and y for streaks). */
export function valueNoise(seed, cellX, cellY = cellX) {
  const s = (typeof seed === 'string' ? hashStr(seed) : seed) >>> 0;
  return (x, y) => {
    const fx = x / cellX;
    const fy = y / cellY;
    const x0 = Math.floor(fx);
    const y0 = Math.floor(fy);
    const tx = smooth(fx - x0);
    const ty = smooth(fy - y0);
    const a = hash2(s, x0, y0);
    const b = hash2(s, x0 + 1, y0);
    const c = hash2(s, x0, y0 + 1);
    const d = hash2(s, x0 + 1, y0 + 1);
    return a + (b - a) * tx + (c - a) * ty + (a - b - c + d) * tx * ty;
  };
}
/** Two octaves of value noise, 0..1: big soft shapes with a little break-up at half the size. */
export function blotch(seed, cell) {
  const s = (typeof seed === 'string' ? hashStr(seed) : seed) >>> 0;
  const big = valueNoise(s, cell);
  const small = valueNoise(s ^ 0x9e3779b9, cell / 2);
  return (x, y) => big(x, y) * 0.68 + small(x, y) * 0.32;
}
/** A value that is constant over each cell (a "cluster"), 0..1. */
export function cells(seed, cellX, cellY = cellX) {
  const s = (typeof seed === 'string' ? hashStr(seed) : seed) >>> 0;
  return (x, y) => hash2(s, Math.floor(x / cellX), Math.floor(y / cellY));
}
export const clamp01 = (v) => (v < 0 ? 0 : v > 1 ? 1 : v);
/** 0 below `lo`, 1 above `hi`, smooth between. */
export const sstep = (lo, hi, v) => {
  const t = clamp01((v - lo) / (hi - lo));
  return t * t * (3 - 2 * t);
};
