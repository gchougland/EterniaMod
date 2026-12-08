// Paints a whole rig by rule: every rectangle of the sheet by the recipe for its island, else for its guide
// material, then the light from above. The texture then follows the model through every change.
//
// A recipe is a function (face, rig) => void that paints one Face (painter.mjs): base colours with fill, blend,
// put and block, lightness with tone, light, mottle, seamH, seamV and rivet, cut-outs with cut. It never adds
// the light: lightPass does that for every face afterwards, from the rest pose.
import { surfacesOf } from './surface.mjs';
import { Face, lightPass, compose } from './painter.mjs';

/**
 * rig         an unwrapped Rig
 * byIsland    { islandKey: recipe }   the paint for one part (and every part that shares its island)
 * byMaterial  { mat: recipe, default: recipe }   the paint for whatever has no recipe of its own, by the `mat`
 *             the part was given for the guide texture
 * context     boxes of other models that shade this one without being painted (occludersFromSolids)
 * assemblyOf  which moving assembly a part belongs to (surface.mjs)
 * light       0..1 or more: how strong the painted light is (1 for flat-shaded models, about 0.5 for 'standard')
 * Returns { width, height, rgba, faces, surfaces }.
 */
export function paintRig(rig, { byIsland = {}, byMaterial = {}, context = [], assemblyOf, ao = true, light = 1 } = {}) {
  const sheet = rig.sheet;
  if (!sheet) throw new Error('paintRig: unwrap() the rig first');
  const surfaces = surfacesOf(rig, { ao, context, assemblyOf });
  const faces = surfaces.map((s) => {
    const f = new Face(s);
    const recipe = byIsland[s.island.key] || byMaterial[s.island.mat] || byMaterial.default;
    if (!recipe) throw new Error(`paintRig: no recipe for island "${s.island.key}" (material "${s.island.mat}") and no byMaterial.default`);
    recipe(f, rig);
    lightPass(f, { strength: light });
    return f;
  });
  return { width: sheet.width, height: sheet.height, rgba: compose(sheet.width, sheet.height, faces), faces, surfaces };
}

/**
 * Faces of boxes with see-through texels, as 'Island:face (n texels)'. A box face must be opaque or the inside
 * of the part shows; only planes (quads) are cut to an outline. It should return nothing.
 */
export function clearBoxTexels(painted) {
  const bad = [];
  for (const f of painted.faces) {
    if (f.s.quad) continue;
    let clear = 0;
    for (const a of f.alpha) if (a < 255) clear++;
    if (clear) bad.push(`${f.key} (${clear} texels)`);
  }
  return bad;
}

/**
 * Gives a guide texture (rig.texture(materials), RGBA bytes of the sheet) the cut-outs the painted texture has
 * on its planes. A whitebox that drew each plane as its whole rectangle would show shapes the model does not
 * have. Changes `pixels` in place and returns it.
 */
export function cutOutlines(pixels, painted) {
  for (const f of painted.faces) {
    if (!f.s.quad) continue;
    for (let q = 0; q < f.h; q++) for (let p = 0; p < f.w; p++) {
      if (f.alpha[q * f.w + p]) continue;
      const [i, j] = f.sheet(p, q);
      pixels[((f.s.y + j) * painted.width + f.s.x + i) * 4 + 3] = 0;
    }
  }
  return pixels;
}
