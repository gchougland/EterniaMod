// Test clips: a well-formed .blockyanim that takes named nodes from rest to a pose and holds it there.
// For the hinge test (turn every animated bone, hide one of everything that can be hidden, and render it) and for
// special poses that must be checked like the rest pose (a crash, a death). Real animation is made with the
// MCP's animation_build or in Blockbench; this only writes poses.
import { qEuler, tidy } from './blocky.mjs';

/**
 * poses    { NodeName: { turn: [x, y, z] degrees about the node's own axes, move: [x, y, z] units, hide: true } }
 * names    a Set of the node names that exist (namesOf(model), with those of every attachment): a pose that
 *          names anything else throws, since the game would ignore it and the test would prove nothing
 * duration frames at 60 a second; the pose is reached at `reach` and held to the end
 * Returns the clip as an object: write it with JSON.stringify. Every animated node carries all five channels
 * and every time is a whole number, as the client requires.
 */
export function poseClip(poses, { names = null, duration = 60, reach = 30 } = {}) {
  if (!Number.isInteger(duration) || !Number.isInteger(reach) || reach < 1 || reach > duration) throw new Error('poseClip: duration and reach are whole frames, with reach within the clip');
  const still = { x: 0, y: 0, z: 0, w: 1 };
  const nodeAnimations = {};
  for (const [name, p] of Object.entries(poses)) {
    if (names && !names.has(name)) throw new Error(`poseClip: no node is named "${name}"`);
    const q = p.turn ? qEuler(...p.turn) : null;
    nodeAnimations[name] = {
      position: p.move ? [{ time: 0, delta: { x: 0, y: 0, z: 0 }, interpolationType: 'smooth' }, { time: reach, delta: { x: p.move[0], y: p.move[1], z: p.move[2] }, interpolationType: 'smooth' }] : [],
      orientation: q ? [{ time: 0, delta: still, interpolationType: 'smooth' }, { time: reach, delta: { x: tidy(q.x), y: tidy(q.y), z: tidy(q.z), w: tidy(q.w) }, interpolationType: 'smooth' }] : [],
      shapeStretch: [],
      // A step shows on the frame after its key, and a step channel needs a key at 0.
      shapeVisible: p.hide ? [{ time: 0, delta: true }, { time: Math.max(1, Math.floor(reach / 2)), delta: false }] : [],
      shapeUvOffset: [],
    };
  }
  return { formatVersion: 1, duration, holdLastKeyframe: true, nodeAnimations };
}
