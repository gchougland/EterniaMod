// UV unwrapping for box models.
//
// One "island" is the unwrapped texture area of one box (or one quad). Parts that are identical,
// or mirror images of each other, point at the same island, so a painter paints it once.
//
// Face conventions (from the official Blockbench plugin): seen from outside the box,
//   front +Z, back -Z, right +X, left -X, top +Y, bottom -Y.
// A face layout is { offset, mirror, angle }: offset is the texel of the face's top-left vertex.

const AX = { '+X': [1, 0, 0], '-X': [-1, 0, 0], '+Y': [0, 1, 0], '-Y': [0, -1, 0], '+Z': [0, 0, 1], '-Z': [0, 0, -1] };
const dot = (a, b) => a[0] * b[0] + a[1] * b[1] + a[2] * b[2];

// R = world direction of the face's "right", D = of its "down", w/h = which box dimension is its width/height.
export const FACES = {
  front: { R: AX['+X'], D: AX['-Y'], w: 'x', h: 'y', letter: 'F' },
  back: { R: AX['-X'], D: AX['-Y'], w: 'x', h: 'y', letter: 'B' },
  right: { R: AX['-Z'], D: AX['-Y'], w: 'z', h: 'y', letter: 'R' },
  left: { R: AX['+Z'], D: AX['-Y'], w: 'z', h: 'y', letter: 'L' },
  top: { R: AX['+X'], D: AX['+Z'], w: 'x', h: 'z', letter: 'T' },
  bottom: { R: AX['+X'], D: AX['-Z'], w: 'x', h: 'z', letter: 'U' },
};

/**
 * A placement says where a face sits inside its island and which way the box axes run on the texture:
 * rect [x, y, w, h] in island texels, au = box axis that runs along +u, av = box axis that runs along +v.
 * Returns the texture directions of the face's own right (U) and down (V), and the texel of its top-left vertex.
 */
export function resolveFace(face, placement) {
  const f = FACES[face];
  const [x, y, w, h] = placement.rect;
  const U = [dot(f.R, AX[placement.au]), dot(f.R, AX[placement.av])];
  const V = [dot(f.D, AX[placement.au]), dot(f.D, AX[placement.av])];
  if (Math.abs(U[0]) + Math.abs(U[1]) !== 1 || Math.abs(V[0]) + Math.abs(V[1]) !== 1 || U[0] * V[0] + U[1] * V[1] !== 0) {
    throw new Error(`face ${face}: placement axes ${placement.au}/${placement.av} do not lie in the face`);
  }
  const origin = [x + (U[0] < 0 || V[0] < 0 ? w : 0), y + (U[1] < 0 || V[1] < 0 ? h : 0)];
  return { U, V, origin, rect: placement.rect };
}

const ANGLE_OF = (v) => (v[0] === 1 ? 0 : v[1] === 1 ? 90 : v[0] === -1 ? 180 : 270);

/** Hytale textureLayout entry for a face, with the island placed at (ix, iy). */
export function faceLayout(face, placement, ix = 0, iy = 0) {
  const { U, V, origin } = resolveFace(face, placement);
  const det = U[0] * V[1] - U[1] * V[0];
  let angle;
  let mirror = { x: false, y: false };
  if (det === 1) angle = ANGLE_OF(U);
  else {
    // A reflection: flip the face's vertical axis when that leaves a small angle, else the horizontal one.
    const a = ANGLE_OF(U);
    if (a < 180) {
      angle = a;
      mirror = { x: false, y: true };
    } else {
      angle = a - 180;
      mirror = { x: true, y: false };
    }
  }
  return { offset: { x: origin[0] + ix, y: origin[1] + iy }, mirror, angle };
}

// ---------------------------------------------------------------- box layouts
// Each returns { id, w, h, faces: { face: {rect, au, av} } } for a box of whole-number size (X, Y, Z).
// Names: the letter is the axis the four "strip" faces wrap around; the two faces across that axis are the caps.
const P = (rect, au, av) => ({ rect, au, av });

function layoutsFull(X, Y, Z) {
  return [
    // Classic strip: left | front | right | back, top and bottom above the front. Every face upright.
    {
      id: 'Y',
      w: 2 * Z + 2 * X,
      h: Z + Y,
      faces: {
        left: P([0, Z, Z, Y], '+Z', '-Y'),
        front: P([Z, Z, X, Y], '+X', '-Y'),
        right: P([Z + X, Z, Z, Y], '-Z', '-Y'),
        back: P([2 * Z + X, Z, X, Y], '-X', '-Y'),
        top: P([Z, 0, X, Z], '+X', '+Z'),
        bottom: P([Z + X, 0, X, Z], '+X', '-Z'),
      },
    },
    // The same strip with the caps laid along the side faces: for walls that run front to back.
    {
      id: 'Yr',
      w: 2 * Z + 2 * X,
      h: X + Y,
      faces: {
        left: P([0, X, Z, Y], '+Z', '-Y'),
        front: P([Z, X, X, Y], '+X', '-Y'),
        right: P([Z + X, X, Z, Y], '-Z', '-Y'),
        back: P([2 * Z + X, X, X, Y], '-X', '-Y'),
        top: P([0, 0, Z, X], '+Z', '-X'),
        bottom: P([Z + X, 0, Z, X], '-Z', '-X'),
      },
    },
    // Wrapped around X: top / front / bottom / back stacked, end caps beside the front. For bars that run side to side.
    {
      id: 'X',
      w: X + 2 * Z,
      h: 2 * Z + 2 * Y,
      faces: {
        top: P([Z, 0, X, Z], '+X', '+Z'),
        front: P([Z, Z, X, Y], '+X', '-Y'),
        bottom: P([Z, Z + Y, X, Z], '+X', '-Z'),
        back: P([Z, 2 * Z + Y, X, Y], '-X', '-Y'),
        left: P([0, Z, Z, Y], '+Z', '-Y'),
        right: P([Z + X, Z, Z, Y], '-Z', '-Y'),
      },
    },
    // Wrapped around Z: left | top | right | bottom as one strip, front and back below. For planks that run front to back.
    {
      id: 'Z',
      w: 2 * X + 2 * Y,
      h: Z + Y,
      faces: {
        left: P([0, 0, Y, Z], '+Y', '+Z'),
        top: P([Y, 0, X, Z], '+X', '+Z'),
        right: P([Y + X, 0, Y, Z], '-Y', '+Z'),
        bottom: P([2 * Y + X, 0, X, Z], '-X', '+Z'),
        front: P([Y, Z, X, Y], '+X', '-Y'),
        back: P([2 * Y + X, Z, X, Y], '-X', '-Y'),
      },
    },
  ];
}

// Opposite faces share one rectangle, as if the paint went straight through the part.
function layoutsPaired(X, Y, Z) {
  const pair = (a, b, pl) => ({ [a]: pl, [b]: pl });
  return [
    {
      id: 'pY',
      w: Z + X,
      h: Z + Y,
      faces: { ...pair('left', 'right', P([0, Z, Z, Y], '+Z', '-Y')), ...pair('front', 'back', P([Z, Z, X, Y], '+X', '-Y')), ...pair('top', 'bottom', P([Z, 0, X, Z], '+X', '+Z')) },
    },
    {
      id: 'pYr',
      w: Z + X,
      h: X + Y,
      faces: { ...pair('left', 'right', P([0, X, Z, Y], '+Z', '-Y')), ...pair('front', 'back', P([Z, X, X, Y], '+X', '-Y')), ...pair('top', 'bottom', P([0, 0, Z, X], '+Z', '-X')) },
    },
    {
      id: 'pZ',
      w: Y + X,
      h: Z + Y,
      faces: { ...pair('left', 'right', P([0, 0, Y, Z], '+Y', '+Z')), ...pair('top', 'bottom', P([Y, 0, X, Z], '+X', '+Z')), ...pair('front', 'back', P([Y, Z, X, Y], '+X', '-Y')) },
    },
  ];
}

// Left/right and front/back share, but the top and the underside each keep their own rectangle:
// for decks and hull blocks that are seen from below as well as from above.
function layoutsSides(X, Y, Z) {
  const pair = (a, b, pl) => ({ [a]: pl, [b]: pl });
  return [
    {
      id: 'sY',
      w: Z + X,
      h: 2 * Z + Y,
      faces: { top: P([Z, 0, X, Z], '+X', '+Z'), ...pair('front', 'back', P([Z, Z, X, Y], '+X', '-Y')), bottom: P([Z, Z + Y, X, Z], '+X', '-Z'), ...pair('left', 'right', P([0, Z, Z, Y], '+Z', '-Y')) },
    },
    {
      id: 'sYw',
      w: Z + 2 * X,
      h: Z + Y,
      faces: { top: P([Z, 0, X, Z], '+X', '+Z'), bottom: P([Z + X, 0, X, Z], '+X', '-Z'), ...pair('left', 'right', P([0, Z, Z, Y], '+Z', '-Y')), ...pair('front', 'back', P([Z, Z, X, Y], '+X', '-Y')) },
    },
    {
      id: 'sZ',
      w: Y + X,
      h: 2 * Z + Y,
      faces: { ...pair('left', 'right', P([0, 0, Y, Z], '+Y', '+Z')), top: P([Y, 0, X, Z], '+X', '+Z'), ...pair('front', 'back', P([Y, Z, X, Y], '+X', '-Y')), bottom: P([Y, Z + Y, X, Z], '+X', '-Z') },
    },
    {
      id: 'sZw',
      w: Y + 2 * X,
      h: Z + Y,
      faces: { ...pair('left', 'right', P([0, 0, Y, Z], '+Y', '+Z')), top: P([Y, 0, X, Z], '+X', '+Z'), bottom: P([Y + X, 0, X, Z], '-X', '+Z'), ...pair('front', 'back', P([Y, Z, X, Y], '+X', '-Y')) },
    },
  ];
}

// How much smaller a layout must be before it replaces a nicer one. Y and X keep every side face upright,
// Yr and pYr turn only the caps, Z and pZ turn the left and right faces on their side.
const NICENESS = { Y: 1, X: 1, pY: 1, sY: 1, sYw: 1, Yr: 0.9, pYr: 0.9, Z: 0.85, pZ: 0.85, sZ: 0.85, sZw: 0.85 };

/** A quarter turn of a whole island (clockwise on the sheet). Nothing is mirrored, so painted detail still reads. */
function turned(l) {
  const NEG = { '+X': '-X', '-X': '+X', '+Y': '-Y', '-Y': '+Y', '+Z': '-Z', '-Z': '+Z' };
  const seen = new Map();
  const faces = {};
  for (const [face, pl] of Object.entries(l.faces)) {
    if (!seen.has(pl)) {
      const [x, y, w, h] = pl.rect;
      seen.set(pl, P([l.h - y - h, x, h, w], NEG[pl.av], pl.au));
    }
    faces[face] = seen.get(pl);
  }
  return { id: `${l.id}t`, w: l.h, h: l.w, faces };
}

/**
 * Picks a layout: the most compact one, unless a nicer one (faces upright) is nearly as small.
 * Islands longer than 256 texels are marked down so the sheet stays a sensible shape, and a tall thin strip
 * is laid on its side. `paired` is false (six rectangles), true (opposite faces share: three), or 'sides'
 * (left/right and front/back share, top and underside do not: four).
 * `force` names a layout id outright. `maxSide` rejects longer layouts when another fits.
 */
export function chooseBoxLayout(size, { paired = false, force = null, maxSide = 512 } = {}) {
  const all = paired === 'sides' ? layoutsSides(size.x, size.y, size.z) : paired ? layoutsPaired(size.x, size.y, size.z) : layoutsFull(size.x, size.y, size.z);
  if (force) {
    const hit = all.find((l) => l.id === force);
    if (!hit) throw new Error(`no layout "${force}" (${all.map((l) => l.id).join(', ')})`);
    return hit;
  }
  const fits = all.filter((l) => Math.max(l.w, l.h) <= maxSide);
  const pool = fits.length ? fits : all;
  const score = (l) => (l.w * l.h * (1 + 0.15 * Math.max(0, Math.max(l.w, l.h) / 256 - 1))) / NICENESS[l.id];
  let pick = pool[0];
  for (const l of pool) if (score(l) < score(pick)) pick = l;
  return pick.h > 128 && pick.h > 2 * pick.w ? turned(pick) : pick;
}

export const quadLayout = (w, h) => ({ id: 'quad', w, h, faces: { front: P([0, 0, w, h], '+X', '-Y') } });

/**
 * Takes faces out of a layout (faces that are never drawn) and closes the island up round what is left: the
 * rectangles that remain are packed again, each as it was (same size, same way up), into the smallest block.
 * Returns false when nothing is left.
 */
export function withoutFaces(layout, gone) {
  for (const face of gone) delete layout.faces[face];
  const rects = [...new Set(Object.values(layout.faces))];
  if (!rects.length) return false;
  // Shelves: tallest first, tried at every width from the widest rectangle to all of them in a row. The
  // smallest block wins, but a block no longer than the island was before is much preferred: one long strip
  // would dictate the width of the whole sheet.
  const order = [...rects].sort((a, b) => b.rect[3] - a.rect[3] || b.rect[2] - a.rect[2]);
  const narrowest = Math.max(...order.map((p) => p.rect[2]));
  const row = order.reduce((s, p) => s + p.rect[2], 0);
  const was = Math.max(layout.w, layout.h);
  let best = null;
  for (let W = narrowest; W <= row; W++) {
    const pos = [];
    let x = 0;
    let y = 0;
    let shelf = 0;
    let wide = 0;
    for (const p of order) {
      if (x + p.rect[2] > W) {
        x = 0;
        y += shelf;
        shelf = 0;
      }
      pos.push([x, y]);
      x += p.rect[2];
      wide = Math.max(wide, x);
      shelf = Math.max(shelf, p.rect[3]);
    }
    const tall = y + shelf;
    const score = wide * tall * (Math.max(wide, tall) > was ? 3 : 1);
    if (!best || score < best.score) best = { score, pos, w: wide, h: tall };
  }
  order.forEach((p, i) => {
    p.rect = [best.pos[i][0], best.pos[i][1], p.rect[2], p.rect[3]];
  });
  layout.w = best.w;
  layout.h = best.h;
  layout.id = `${layout.id}-`;
  return true;
}

// ---------------------------------------------------------------- packing
/**
 * Places islands on a sheet in the order given, each in the lowest free spot it fits (then the leftmost).
 * Placing one splits the free space to its right and below it, so later, smaller islands back-fill the gaps:
 * groups stay together, with their small parts tucked into the holes.
 * Returns { width, height, fill } and sets island.x / island.y.
 */
export function packIslands(islands, { gutter = 2, width = null, minWidth = 64, maxWidth = 1024 } = {}) {
  const widest = Math.max(...islands.map((i) => i.w)) + gutter * 2;
  const run = (W) => {
    const free = [{ x: gutter, y: gutter, w: W - 2 * gutter, h: Infinity }];
    const pos = [];
    let bottom = 0;
    for (const isl of islands) {
      let pick = -1;
      for (let i = 0; i < free.length; i++) {
        const r = free[i];
        if (isl.w > r.w || isl.h > r.h) continue;
        if (pick < 0 || r.y < free[pick].y || (r.y === free[pick].y && r.x < free[pick].x)) pick = i;
      }
      const r = free.splice(pick, 1)[0];
      pos.push([r.x, r.y]);
      bottom = Math.max(bottom, r.y + isl.h);
      // To the right of the island, as tall as the island; below it, the full width of the space it took.
      if (r.w - isl.w - gutter > 0) free.push({ x: r.x + isl.w + gutter, y: r.y, w: r.w - isl.w - gutter, h: isl.h });
      if (r.h - isl.h - gutter > 0) free.push({ x: r.x, y: r.y + isl.h + gutter, w: r.w, h: r.h - isl.h - gutter });
    }
    return { pos, H: Math.ceil((bottom + gutter) / 32) * 32 };
  };
  let best = null;
  const from = width ?? Math.max(minWidth, Math.ceil(widest / 32) * 32);
  const to = width ?? maxWidth;
  for (let W = from; W <= to; W += 32) {
    const r = run(W);
    const ratio = Math.max(W / r.H, r.H / W);
    // Smallest area wins; shapes more than 2:1 are penalised so the sheet stays easy to view.
    const score = W * r.H * (ratio > 2 ? ratio / 2 : 1);
    if (!best || score < best.score) best = { W, ...r, score };
  }
  islands.forEach((isl, i) => {
    [isl.x, isl.y] = best.pos[i];
  });
  const used = islands.reduce((s, i) => s + i.w * i.h, 0);
  return { width: best.W, height: best.H, fill: used / (best.W * best.H), score: best.score };
}

// ---------------------------------------------------------------- template texture
const GLYPHS = {
  F: ['111', '100', '110', '100', '100'],
  B: ['110', '101', '110', '101', '110'],
  L: ['100', '100', '100', '100', '111'],
  R: ['110', '101', '110', '101', '101'],
  T: ['111', '010', '010', '010', '010'],
  U: ['101', '101', '101', '101', '111'],
  Q: ['010', '101', '101', '111', '011'],
};
const SHADE = { top: 1, front: 0.93, back: 0.86, left: 0.8, right: 0.8, bottom: 0.64 };
const hex = (h) => [parseInt(h.slice(1, 3), 16), parseInt(h.slice(3, 5), 16), parseInt(h.slice(5, 7), 16)];

/**
 * Draws a flat guide texture: every face filled with its material colour (lighter on top, darker underneath,
 * as vanilla paints light), a one-texel darker frame, and a letter that is upright on the model
 * (F front, B back, L left, R right, T top, U underside, Q quad).
 */
export function drawTemplate(islands, width, height, materials) {
  const px = new Uint8Array(width * height * 4);
  const put = (x, y, c) => {
    if (x < 0 || y < 0 || x >= width || y >= height) throw new Error(`texel ${x},${y} outside ${width}x${height}`);
    const i = (y * width + x) * 4;
    px[i] = c[0];
    px[i + 1] = c[1];
    px[i + 2] = c[2];
    px[i + 3] = 255;
  };
  for (const isl of islands) {
    const base = hex(materials[isl.mat] ?? materials.default);
    const done = new Set();
    for (const [face, pl] of Object.entries(isl.layout.faces)) {
      const key = pl.rect.join(',');
      if (done.has(key)) continue; // a shared rectangle is painted once, by its first face
      done.add(key);
      const { U, V, origin } = resolveFace(face, pl);
      const f = FACES[face];
      const W = isl.quad ? isl.quad.w : isl.size[f.w];
      const H = isl.quad ? isl.quad.h : isl.size[f.h];
      const s = isl.fullbright ? 1 : SHADE[face];
      const fill = base.map((c) => Math.round(c * s));
      const frame = fill.map((c) => Math.round(c * 0.72));
      const ink = fill.map((c) => Math.round(c * 0.55));
      const glyph = GLYPHS[isl.quad ? 'Q' : f.letter];
      const at = (a, b) => [
        isl.x + origin[0] + U[0] * a + V[0] * b - (U[0] < 0 || V[0] < 0 ? 1 : 0),
        isl.y + origin[1] + U[1] * a + V[1] * b - (U[1] < 0 || V[1] < 0 ? 1 : 0),
      ];
      const showGlyph = W >= 9 && H >= 9;
      // A ribbon is paint, as on vanilla's gift boxes: a band up the middle of every side, a cross on top and underneath.
      const band = isl.ribbon ? hex(materials[isl.ribbon] ?? materials.default).map((c) => Math.round(c * s)) : null;
      const bw = Math.max(2, 2 * Math.round(Math.min(W, H) / 10));
      const onBand = (v, len) => Math.abs(v - (len - 1) / 2) < bw / 2;
      const crossed = face === 'top' || face === 'bottom';
      for (let b = 0; b < H; b++) {
        for (let a = 0; a < W; a++) {
          let c = fill;
          if (band && (onBand(a, W) || (crossed && onBand(b, H)))) c = band;
          if (a === 0 || b === 0 || a === W - 1 || b === H - 1) c = frame;
          else if (showGlyph && a >= 2 && a < 5 && b >= 2 && b < 7 && glyph[b - 2][a - 2] === '1') c = ink;
          const [x, y] = at(a, b);
          put(x, y, c);
        }
      }
    }
  }
  return px;
}
