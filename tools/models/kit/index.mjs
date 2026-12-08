// Model kit: build a Hytale .blockymodel, its guide texture and a painted texture from a script.
// No dependencies (Node 20 or newer). Copy this folder into the mod as tools/models/kit and start a build from
// a template of the hytale-model-design skill, which this kit ships in: assets/model-build.template.mjs (an
// entity), block-build.template.mjs (furniture and block props) or item-build.template.mjs (a held item). The
// reference is that skill's references/kit.md; why the kit does what it does is in its structure.md, joints.md,
// uvs.md, painting.md and style-match.md.
//
// Keep the version line when you copy it, so copies can be told apart.
// 1.0.0 (2026-11-20): the build library of FeastmasterSantaBoss, made general.
// 1.1.0 (2026-11-21): measured colours (paint/measure.mjs: materialsOf, rampOf, ramp) and faces that follow a
//   ramp when shaded; checkCell for block models; decodePng reads palette and 16-bit files, as vanilla ships.
//   Painting without ramps gives the same bytes as 1.0.0.
// 1.1.1 (2026-11-28): sharedPlanes measures what shows of two faces on one plane over their whole overlap. It
//   judged the middle of the overlap alone, and passed a pair whose middle is covered and whose rim shows (a
//   sleeve's end flush on a forearm's, under the upper arm). A build that passed before can stop on such a pair.
export const KIT_VERSION = '1.1.1 (2026-11-28)';

export * from './blocky.mjs'; // vectors, quaternions, pose(): world placement of a written model, at rest or in a clip
export { Rig } from './rig.mjs'; // describe a model in rest positions; unwrap; write the model and a guide texture
export * from './uv.mjs'; // box layouts, island packing, the guide texture
export { drawUvMap } from './uvmap.mjs'; // a numbered, labelled picture of the sheet for whoever paints it
export * from './png.mjs'; // PNG bytes in and out
export * from './joints.mjs'; // open joints, loose contacts, shared planes
export * from './hidden.mjs'; // faces that can never be seen, and the check that they stay unseen
export * from './checks.mjs'; // what a build verifies before it writes
export { poseClip } from './clip.mjs'; // a clip that holds a pose: the hinge test, a crash pose
export * from './paint/color.mjs'; // Lab colour, and shade(): darker and cooler, lighter and warmer
export * from './paint/noise.mjs'; // repeatable soft randomness: never per texel
export { Face, lightPass, compose } from './paint/painter.mjs'; // one painted rectangle, the light from above, the sheet
export { surfacesOf, occludersFromSolids } from './paint/surface.mjs'; // where each rectangle sits on the model
export * from './paint/rigpaint.mjs'; // paint a whole rig by recipe
export { materialsOf, ramp, rampOf, nearestMaterial } from './paint/measure.mjs'; // a vanilla set's colours, measured, to paint with
