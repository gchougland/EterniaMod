// Measuring a texture, so that paint is matched to a named vanilla set by numbers and not by eye.
//
//   import { materialsOf, decodePng } from './kit/index.mjs';
//   const m = materialsOf(decodePng(fs.readFileSync(vanillaTexture)));
//   m.materials[0]   ->  { share, base, dark, light, hex: { base, dark, light }, L: [p10, p50, p90], chroma, hue }
//
//   node tools/models/kit/paint/measure.mjs <texture.png> [more.png ...] [--k 5]     prints the same as a table
//
// A "material" here is a family of texels of one hue (wood, cloth, gold), whatever their lightness: texels are
// grouped by hue angle alone, and texels with too little chroma to have a hue are one group of their own (iron,
// stone). So a board's dark seam, its face and its lit edge fall in one group, and the group's own lightness
// range says how hard it is shaded. Measure, then write the numbers into the build script with the file they
// came from. Nothing of the texture itself is copied.
import fs from 'node:fs';
import { pathToFileURL } from 'node:url';
import { rgb2lab, lab2rgb } from './color.mjs';
import { decodePng } from '../png.mjs';

const hex = (c) => '#' + lab2rgb(c.L, c.a, c.b).map((v) => v.toString(16).padStart(2, '0')).join('');
const hueOf = (c) => ((Math.atan2(c.b, c.a) * 180) / Math.PI + 360) % 360;
/** The angle between two hues, 0 to 180. */
const turn = (p, q) => {
  const d = Math.abs(p - q) % 360;
  return d > 180 ? 360 - d : d;
};
const meanOf = (list) => {
  const s = { L: 0, a: 0, b: 0 };
  for (const p of list) {
    s.L += p.L;
    s.a += p.a;
    s.b += p.b;
  }
  const n = Math.max(1, list.length);
  return { L: s.L / n, a: s.a / n, b: s.b / n };
};
const round = (c) => ({ L: Number(c.L.toFixed(1)), a: Number(c.a.toFixed(1)), b: Number(c.b.toFixed(1)) });

/**
 * The materials of a texture, largest first.
 *   image      { width, height, rgba } as decodePng gives it
 *   k          most materials to look for (fewer come back when hues are closer than `merge` degrees)
 *   region     [x0, y0, x1, y1] to measure a part of the sheet only (one face, one board)
 *   minShare   groups smaller than this share of the opaque texels are dropped as accents (listed in `accents`)
 *   greyBelow  texels of less chroma than this are the grey material
 * Each material has `base` (the middle of its lightness), `dark` and `light` (its darkest and lightest fifth:
 * what its seams and its lit edges are painted with), their hex values, `L` as [p10, p50, p90], and `chroma`
 * and `hue` (degrees) of the base. `whole` has the texture's median HSV saturation and value, the measures
 * texture_check reports as Smed and Vmed.
 */
export function materialsOf(image, { k = 5, region = null, minShare = 0.03, merge = 18, greyBelow = 6, iterations = 12 } = {}) {
  const { width, height, rgba } = image;
  const [x0, y0, x1, y1] = region ?? [0, 0, width, height];
  const texels = [];
  const sats = [];
  const vals = [];
  for (let y = Math.max(0, y0); y < Math.min(height, y1); y++) {
    for (let x = Math.max(0, x0); x < Math.min(width, x1); x++) {
      const i = (y * width + x) * 4;
      if (rgba[i + 3] < 128) continue;
      const [r, g, b] = [rgba[i], rgba[i + 1], rgba[i + 2]];
      texels.push(rgb2lab(r, g, b));
      const mx = Math.max(r, g, b);
      const mn = Math.min(r, g, b);
      sats.push(mx ? (mx - mn) / mx : 0);
      vals.push(mx / 255);
    }
  }
  if (!texels.length) return { texels: 0, materials: [], accents: [], whole: null };
  const median = (list) => [...list].sort((p, q) => p - q)[Math.floor(list.length / 2)];

  // Grey first: texels with no hue to speak of. The rest are grouped by hue angle: seeds are the most crowded
  // six-degree slices of the hue circle, each at least `merge` degrees from the ones before.
  const grey = [];
  const coloured = [];
  for (const p of texels) (Math.hypot(p.a, p.b) < greyBelow ? grey : coloured).push({ p, hue: hueOf(p) });
  const slices = new Array(60).fill(0);
  for (const t of coloured) slices[Math.floor(t.hue / 6) % 60]++;
  const ranked = slices.map((n, i) => ({ n, hue: i * 6 + 3 })).filter((s) => s.n).sort((p, q) => q.n - p.n);
  let centres = [];
  for (const s of ranked) {
    if (centres.length >= k - (grey.length ? 1 : 0)) break;
    if (centres.every((c) => turn(c, s.hue) >= merge)) centres.push(s.hue);
  }
  let groups = [];
  for (let it = 0; it < iterations && centres.length; it++) {
    groups = centres.map(() => []);
    for (const t of coloured) {
      let best = 0;
      for (let i = 1; i < centres.length; i++) if (turn(t.hue, centres[i]) < turn(t.hue, centres[best])) best = i;
      groups[best].push(t);
    }
    // The mean of angles is taken on the circle, or reds either side of 0 degrees would average to cyan.
    const next = groups.map((g, i) => (g.length ? (((Math.atan2(g.reduce((s, t) => s + Math.sin((t.hue * Math.PI) / 180), 0), g.reduce((s, t) => s + Math.cos((t.hue * Math.PI) / 180), 0)) * 180) / Math.PI) + 360) % 360 : centres[i]));
    const moved = next.reduce((m, c, i) => Math.max(m, turn(c, centres[i])), 0);
    centres = next;
    if (moved < 0.05) break;
  }
  groups = [grey, ...groups].map((g) => g.map((t) => t.p));
  const describe = (g) => {
    const byL = [...g].sort((p, q) => p.L - q.L);
    const at = (t) => byL[Math.min(byL.length - 1, Math.floor(t * byL.length))].L;
    const fifth = Math.max(1, Math.floor(byL.length / 5));
    const mid = byL.slice(Math.floor(byL.length * 0.4), Math.max(Math.floor(byL.length * 0.4) + 1, Math.ceil(byL.length * 0.6)));
    const base = meanOf(mid);
    const dark = meanOf(byL.slice(0, fifth));
    const light = meanOf(byL.slice(-fifth));
    return {
      share: Number((g.length / texels.length).toFixed(3)),
      base: round(base),
      dark: round(dark),
      light: round(light),
      hex: { base: hex(base), dark: hex(dark), light: hex(light) },
      L: [at(0.1), at(0.5), at(0.9)].map((v) => Number(v.toFixed(1))),
      chroma: Number(Math.hypot(base.a, base.b).toFixed(1)),
      hue: Number(hueOf(base).toFixed(0)),
    };
  };
  const all = groups.filter((g) => g.length).map(describe).sort((p, q) => q.share - p.share);
  const whole = meanOf(texels);
  return {
    texels: texels.length,
    materials: all.filter((m) => m.share >= minShare),
    accents: all.filter((m) => m.share < minShare),
    whole: { mean: round(whole), hex: hex(whole), saturation: Number(median(sats).toFixed(3)), value: Number(median(vals).toFixed(3)) },
  };
}

/**
 * A material's colour at every lightness: the thing to paint with when a model must match a vanilla set.
 *
 * A painter thinks in lightness (this board a little darker, a seam much darker, a lit edge lighter). What colour
 * a material is at each lightness is the set's own: vanilla's Village wood keeps one hue and loses chroma evenly
 * into its shadows, and turns orange and stronger in its highlights, which no general rule for "darker" gives.
 * `stops` are [L, a, b] in rising L: measured ones from `rampOf`, written into the build script as numbers.
 * Returns { stops, at(L) -> { L, a, b }, tone(L) }. Below the first stop the colour fades toward black along the
 * line to it; above the last it keeps the last stop's a and b. Paint with `tone(L)`: a face remembers which
 * texels were painted with a ramp's tone, and when their lightness offsets and the light are added at the end
 * those texels move along the ramp instead of through the kit's general `shade()`.
 */
export function ramp(stops) {
  const s = [...stops].sort((p, q) => p[0] - q[0]);
  if (!s.length) throw new Error('ramp: no stops');
  const at = (L) => {
    if (L <= s[0][0]) {
      const k = Math.max(0, L) / Math.max(1e-6, s[0][0]);
      return { L, a: s[0][1] * k, b: s[0][2] * k };
    }
    for (let i = 1; i < s.length; i++) {
      if (L <= s[i][0]) {
        const t = (L - s[i - 1][0]) / (s[i][0] - s[i - 1][0]);
        return { L, a: s[i - 1][1] + (s[i][1] - s[i - 1][1]) * t, b: s[i - 1][2] + (s[i][2] - s[i - 1][2]) * t };
      }
    }
    const last = s[s.length - 1];
    return { L, a: last[1], b: last[2] };
  };
  const self = { stops: s, at };
  /** The material at lightness L, as a colour to paint with: texels painted with it follow the ramp when lit or shaded. */
  self.tone = (L) => ({ ...at(L), ramp: self });
  return self;
}

/**
 * Measures a material's ramp from one or more textures: the median a and b of its texels at each step of
 * lightness. `hue` is the window of hue angles (degrees) that is the material ([30, 75] is brown wood) and
 * `minChroma` keeps greys out of it; for a grey material give `maxChroma` instead and leave `hue` out.
 * Returns { stops: [[L, a, b], ...], counts, texels } with steps that hold fewer than `minTexels` left out.
 */
export function rampOf(images, { hue = null, minChroma = 8, maxChroma = Infinity, step = 4, minTexels = 30 } = {}) {
  const bins = new Map();
  let texels = 0;
  for (const image of [].concat(images)) {
    const { rgba } = image;
    for (let i = 0; i < rgba.length; i += 4) {
      if (rgba[i + 3] < 128) continue;
      const c = rgb2lab(rgba[i], rgba[i + 1], rgba[i + 2]);
      const chroma = Math.hypot(c.a, c.b);
      if (chroma > maxChroma) continue;
      if (hue) {
        if (chroma < minChroma) continue;
        const h = ((Math.atan2(c.b, c.a) * 180) / Math.PI + 360) % 360;
        const inside = hue[0] <= hue[1] ? h >= hue[0] && h <= hue[1] : h >= hue[0] || h <= hue[1];
        if (!inside) continue;
      }
      const key = Math.round(c.L / step) * step;
      if (!bins.has(key)) bins.set(key, []);
      bins.get(key).push(c);
      texels++;
    }
  }
  const median = (list, f) => list.map(f).sort((p, q) => p - q)[list.length >> 1];
  const keys = [...bins.keys()].sort((p, q) => p - q).filter((key) => bins.get(key).length >= minTexels);
  return {
    stops: keys.map((key) => [key, Number(median(bins.get(key), (c) => c.a).toFixed(1)), Number(median(bins.get(key), (c) => c.b).toFixed(1))]),
    counts: keys.map((key) => bins.get(key).length),
    texels,
  };
}

/** How far a colour is from the nearest material of a measured texture, in Lab (2 to 3 is just visible side by side). */
export function nearestMaterial(lab, measured) {
  let best = null;
  for (const m of measured.materials) {
    const d = Math.hypot(lab.L - m.base.L, lab.a - m.base.a, lab.b - m.base.b);
    if (!best || d < best.distance) best = { material: m, distance: Number(d.toFixed(1)) };
  }
  return best;
}

// Run as a script: print the materials of each texture named, or one material's ramp over all of them.
if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const args = process.argv.slice(2);
  const take = (flag) => {
    const i = args.indexOf(flag);
    return i >= 0 ? args.splice(i, 2)[1] : null;
  };
  const k = Number(take('--k') ?? 5);
  const rampHue = take('--ramp'); // "30:75" a hue window in degrees, or "grey" for texels of chroma under 8
  if (!args.length) {
    console.error('usage: node measure.mjs <texture.png> [more.png ...] [--k 5]\n       node measure.mjs --ramp 30:75 <texture.png> [more.png ...]   (or --ramp grey)');
    process.exit(2);
  }
  if (rampHue) {
    const images = args.map((file) => decodePng(fs.readFileSync(file)));
    const options = rampHue === 'grey' ? { maxChroma: 8 } : { hue: rampHue.split(':').map(Number) };
    const r = rampOf(images, options);
    console.log(`ramp over ${args.length} texture(s), ${r.texels} texels (${rampHue}): [L, a, b]`);
    console.log(`[${r.stops.map((s) => `[${s.join(', ')}]`).join(', ')}]`);
    r.stops.forEach((s, i) => console.log(`  L ${String(s[0]).padStart(3)}  ${hex({ L: s[0], a: s[1], b: s[2] })}  ${String(r.counts[i]).padStart(6)} texels`));
    process.exit(0);
  }
  for (const file of args) {
    const m = materialsOf(decodePng(fs.readFileSync(file)), { k });
    console.log(`${file}\n  whole: ${m.whole.hex}  saturation ${m.whole.saturation}  value ${m.whole.value}  (${m.texels} texels)`);
    for (const x of m.materials) {
      console.log(`  ${String(Math.round(x.share * 100)).padStart(3)}%  base ${x.hex.base}  dark ${x.hex.dark}  light ${x.hex.light}  L ${x.L.join(' / ')}  chroma ${x.chroma}  hue ${x.hue}`);
    }
    if (m.accents.length) console.log(`  accents: ${m.accents.map((x) => `${x.hex.base} ${(x.share * 100).toFixed(1)}%`).join(', ')}`);
  }
}
