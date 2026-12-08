// Rig builder: describe a model in world-space rest positions, get a .blockymodel and a guide texture.
//
// Placement options for every node:
//   parent  name of the parent node (omit for a root)
//   at      [x, y, z] pivot in MODEL space at rest          (or)
//   pos     [x, y, z] position relative to the parent's box centre, in the parent's frame
//   rot     [x, y, z] degrees about the node's own X, then Y, then Z (relative to the parent)
//   upright true = rest square to the model whatever the parents' rotation (lanterns, bells)
// Boxes:
//   from/to [x, y, z] opposite corners in MODEL space (only for parts whose total rotation is zero)   (or)
//   size    [x, y, z] whole numbers, with `offset` [x, y, z] from the pivot in the node's own frame
//   stretch [x, y, z]
//   joins   [names] parts this one is joined to along an edge (see declaredJoints)
// Quads: size [w, h], normal '+Z' etc., offset, doubleSided; transparent (any shape) for see-through texels
// UVs (uv: {...}):
//   key     island name; parts with the same key share one island (they must be the same size)
//   group   which block of the texture sheet the island is packed into
//   mat     material name, only used to colour the guide texture
//   ribbon  material name of a ribbon painted across the island on the guide texture (gift boxes)
//   paired  opposite faces share one rectangle
//   layout  force a layout id from uv.mjs
import { v3, vadd, vsub, qmul, qrot, qinv, qnorm, qEuler, QID, tidy } from './blocky.mjs';
import { chooseBoxLayout, quadLayout, faceLayout, packIslands, drawTemplate, resolveFace, withoutFaces } from './uv.mjs';

const V = (a) => (Array.isArray(a) ? v3(a[0], a[1], a[2]) : a);
const isWhole = (n) => Number.isInteger(n) && n >= 1;

export class Rig {
  constructor({ shading = 'flat', groups = [], format = 'character' } = {}) {
    this.shading = shading;
    this.format = format;
    this.groupOrder = groups;
    this.roots = [];
    this.nodes = new Map();
    this.islands = new Map();
    this.sheet = null;
  }

  bone(name, o = {}) {
    return this.#add(name, { ...o, type: 'none' });
  }
  box(name, o) {
    return this.#add(name, { ...o, type: 'box' });
  }
  quad(name, o) {
    return this.#add(name, { ...o, type: 'quad' });
  }
  /**
   * Root of an attachment: a shapeless node flagged isPiece and named after a bone of the base model.
   * In game the client drops it and hangs its children from that bone. `frame` is the bone's rest frame
   * ({ centre, rot }), so children can be placed in model space and the file also looks right opened alone.
   */
  piece(name, frame) {
    return this.#add(name, { type: 'none', piece: true, at: [frame.centre.x, frame.centre.y, frame.centre.z], quat: frame.rot });
  }

  #add(name, o) {
    if (this.nodes.has(name)) throw new Error(`duplicate node name "${name}"`);
    const parent = o.parent ? this.nodes.get(o.parent) : null;
    if (o.parent && !parent) throw new Error(`"${name}": unknown parent "${o.parent}"`);
    const pw = parent ? parent.world : { centre: v3(), rot: QID };
    // upright: cancel every rotation above, so the node rests square to the model (for things that hang).
    const quat = o.upright ? qinv(pw.rot) : o.quat ? qnorm(o.quat) : o.rot ? qEuler(...o.rot) : QID;
    const rot = qnorm(qmul(pw.rot, quat));

    let size = o.size ? [...o.size] : null;
    let boxCentre = o.center ? V(o.center) : null;
    if (o.from && o.to) {
      const a = V(o.from);
      const b = V(o.to);
      size = [Math.abs(b.x - a.x), Math.abs(b.y - a.y), Math.abs(b.z - a.z)];
      boxCentre = v3((a.x + b.x) / 2, (a.y + b.y) / 2, (a.z + b.z) / 2);
      if (Math.abs(rot.w) < 0.99999) throw new Error(`"${name}": from/to needs an unrotated part; use at + rot + offset + size`);
    }
    let pivot;
    let pos;
    if (o.at) {
      pivot = V(o.at);
      pos = qrot(qinv(pw.rot), vsub(pivot, pw.centre));
    } else if (o.pos) {
      pos = V(o.pos);
      pivot = vadd(pw.centre, qrot(pw.rot, pos));
    } else if (boxCentre) {
      pivot = boxCentre;
      pos = qrot(qinv(pw.rot), vsub(pivot, pw.centre));
    } else {
      pos = v3();
      pivot = pw.centre;
    }
    const offset = boxCentre ? qrot(qinv(rot), vsub(boxCentre, pivot)) : o.offset ? V(o.offset) : v3();
    const centre = vadd(pivot, qrot(rot, offset));

    const node = {
      name,
      type: o.type,
      parent,
      children: [],
      pos,
      quat,
      offset,
      stretch: o.stretch ? V(o.stretch) : v3(1, 1, 1),
      size,
      normal: o.normal || '+Z',
      doubleSided: o.doubleSided ?? o.type === 'quad',
      // Its texture has see-through texels to blend: every face is written with "transparent": true, as vanilla does.
      transparent: !!o.transparent,
      piece: !!o.piece,
      visible: o.visible ?? true,
      joins: o.joins || [],
      shading: o.shading || this.shading,
      uv: o.type === 'none' ? null : { key: name, group: 'Misc', mat: 'default', paired: false, layout: null, ...(o.uv || {}) },
      world: { pivot, rot, centre },
    };
    if (node.type === 'box') {
      if (!size || size.length !== 3 || !size.every(isWhole)) throw new Error(`"${name}": box size must be three whole numbers, got ${JSON.stringify(size)}`);
    } else if (node.type === 'quad') {
      if (!size || size.length !== 2 || !size.every(isWhole)) throw new Error(`"${name}": quad size must be two whole numbers, got ${JSON.stringify(size)}`);
    }
    for (const s of [node.stretch.x, node.stretch.y, node.stretch.z]) {
      if (Math.abs(s) < 0.5 || Math.abs(s) > 2) throw new Error(`"${name}": stretch ${s} is outside 0.5 to 2`);
    }
    (parent ? parent.children : this.roots).push(node);
    this.nodes.set(name, node);
    return node;
  }

  /**
   * Mirror image of a part and everything under it, across the model's centre plane (X = 0).
   * The copy uses the same UV islands with the shape flipped, the way vanilla mirrors limbs.
   * `root` gives the copy a rest turn of its own in place of the mirror image of the source's, for a part that
   * should not quite match its twin (a cannon aimed a little differently on each side): { rot: [x, y, z] } or
   * { quat }, stated as it would be for the left-hand part. It is mirrored with everything else.
   */
  mirror(srcName, rename = (n) => n.replace(/^L-/, 'R-'), root = null) {
    const src = this.nodes.get(srcName);
    if (!src) throw new Error(`mirror: unknown node "${srcName}"`);
    const clone = (n, parent) => {
      const name = rename(n.name);
      if (name === n.name) throw new Error(`mirror: "${n.name}" needs a name that changes (start it with L-)`);
      if (this.nodes.has(name)) throw new Error(`mirror: "${name}" already exists`);
      const pw = parent ? parent.world : { centre: v3(), rot: QID };
      const pos = v3(-n.pos.x, n.pos.y, n.pos.z);
      const own = n === src && root ? (root.quat ? qnorm(root.quat) : qEuler(...root.rot)) : n.quat;
      const quat = { x: own.x, y: -own.y, z: -own.z, w: own.w };
      const offset = v3(-n.offset.x, n.offset.y, n.offset.z);
      const pivot = vadd(pw.centre, qrot(pw.rot, pos));
      const rot = qnorm(qmul(pw.rot, quat));
      const c = {
        ...n,
        name,
        parent,
        children: [],
        pos,
        quat,
        offset,
        stretch: n.type === 'none' ? n.stretch : v3(-n.stretch.x, n.stretch.y, n.stretch.z),
        joins: n.joins.map(rename),
        uv: n.uv ? { ...n.uv } : null,
        world: { pivot, rot, centre: vadd(pivot, qrot(rot, offset)) },
      };
      (parent ? parent.children : this.roots).push(c);
      this.nodes.set(name, c);
      for (const ch of n.children) clone(ch, c);
      return c;
    };
    return clone(src, src.parent);
  }

  /**
   * Lays every shape out on one texture sheet. Returns { width, height, fill, islands }.
   * `hidden` (Map of node name -> Set of face names, from hidden.mjs) names faces that are never seen: they
   * get no layout, so they are not drawn, and a rectangle that no drawn face uses is taken off the sheet.
   */
  unwrap({ gutter = 2, width = null, maxSide = 512, hidden = new Map() } = {}) {
    this.hidden = hidden;
    this.islands.clear();
    for (const n of this.nodes.values()) {
      if (!n.uv) continue;
      const sig = n.size.join('x');
      let isl = this.islands.get(n.uv.key);
      if (!isl) {
        const layout = n.type === 'quad' ? quadLayout(n.size[0], n.size[1]) : chooseBoxLayout({ x: n.size[0], y: n.size[1], z: n.size[2] }, { paired: n.uv.paired, force: n.uv.layout, maxSide });
        isl = {
          key: n.uv.key,
          group: n.uv.group,
          mat: n.uv.mat,
          ribbon: n.uv.ribbon || null,
          sig,
          layout,
          w: layout.w,
          h: layout.h,
          size: n.type === 'box' ? { x: n.size[0], y: n.size[1], z: n.size[2] } : null,
          quad: n.type === 'quad' ? { w: n.size[0], h: n.size[1] } : null,
          fullbright: n.shading === 'fullbright',
          users: [],
        };
        this.islands.set(isl.key, isl);
      } else if (isl.sig !== sig || (isl.quad ? 'quad' : 'box') !== n.type) {
        throw new Error(`UV island "${isl.key}" is shared by parts of different sizes: ${isl.users[0]} (${isl.sig}) and ${n.name} (${sig})`);
      }
      isl.users.push(n.name);
    }
    // A rectangle goes when every face drawn from it, on every part that uses the island, is hidden.
    for (const isl of [...this.islands.values()]) {
      const byRect = new Map();
      for (const [face, pl] of Object.entries(isl.layout.faces)) byRect.set(pl, [...(byRect.get(pl) || []), face]);
      const gone = [];
      for (const faces of byRect.values()) if (isl.users.every((u) => faces.every((f) => hidden.get(u)?.has(f)))) gone.push(...faces);
      if (!gone.length) continue;
      if (withoutFaces(isl.layout, gone)) {
        isl.w = isl.layout.w;
        isl.h = isl.layout.h;
      } else this.islands.delete(isl.key);
    }
    // Groups stay together on the sheet. The group with the tallest island goes first, so shelves get shorter
    // down the sheet and little is wasted; groupOrder only breaks ties.
    const tallest = new Map();
    for (const isl of this.islands.values()) tallest.set(isl.group, Math.max(tallest.get(isl.group) ?? 0, isl.h));
    const order = (g) => {
      const i = this.groupOrder.indexOf(g);
      return i < 0 ? this.groupOrder.length : i;
    };
    const within = (a, b) => b.h - a.h || b.w - a.w || a.key.localeCompare(b.key);
    let list = [...this.islands.values()].sort((a, b) => tallest.get(b.group) - tallest.get(a.group) || order(a.group) - order(b.group) || within(a, b));
    let packed = packIslands(list, { gutter, width });
    // That order is a good guess, not the best: with few groups, every order of the groups is tried and the
    // tightest sheet kept. Groups still stay together, and each is still laid tallest island first.
    const groups = [...new Set(list.map((i) => i.group))];
    if (groups.length > 1 && groups.length <= 6) {
      const orders = (items) => (items.length < 2 ? [items] : items.flatMap((g, i) => orders([...items.slice(0, i), ...items.slice(i + 1)]).map((rest) => [g, ...rest])));
      for (const o of orders(groups)) {
        const trial = [...this.islands.values()].sort((a, b) => o.indexOf(a.group) - o.indexOf(b.group) || within(a, b));
        const p = packIslands(trial, { gutter, width });
        if (p.score < packed.score - 1e-6) {
          packed = p;
          list = trial;
        }
      }
      // Mixing the groups, tallest island first whatever its group, packs tighter still. It is only taken when
      // it saves a twentieth of the sheet or more: islands of one group side by side are easier to paint.
      const mixed = [...this.islands.values()].sort((a, b) => b.h - a.h || order(a.group) - order(b.group) || b.w - a.w || a.key.localeCompare(b.key));
      const p = packIslands(mixed, { gutter, width });
      if (p.score < packed.score * 0.95) list = mixed;
      packed = packIslands(list, { gutter, width }); // leaves every island placed as in the order kept
    }
    this.sheet = { ...packed, islands: list };
    return this.sheet;
  }

  texture(materials) {
    if (!this.sheet) throw new Error('unwrap() first');
    return drawTemplate(this.sheet.islands, this.sheet.width, this.sheet.height, materials);
  }

  /** Every rectangle a face occupies on the sheet, for checks: [{ node, face, x, y, w, h, island }]. */
  faceRects() {
    const out = [];
    for (const n of this.nodes.values()) {
      if (!n.uv) continue;
      const isl = this.islands.get(n.uv.key);
      if (!isl) continue;
      for (const [face, pl] of Object.entries(isl.layout.faces)) {
        if (this.hidden?.get(n.name)?.has(face)) continue;
        const { rect } = resolveFace(face, pl);
        out.push({ node: n.name, face, island: isl.key, x: isl.x + rect[0], y: isl.y + rect[1], w: rect[2], h: rect[3] });
      }
    }
    return out;
  }

  toModel() {
    if (!this.sheet) throw new Error('unwrap() first');
    let id = 0;
    const vec = (v) => ({ x: tidy(v.x), y: tidy(v.y), z: tidy(v.z) });
    const emit = (n) => {
      const settings = { isPiece: n.piece };
      const textureLayout = {};
      if (n.type === 'box') settings.size = { x: n.size[0], y: n.size[1], z: n.size[2] };
      if (n.type === 'quad') {
        settings.size = { x: n.size[0], y: n.size[1] };
        settings.normal = n.normal;
      }
      if (n.uv) {
        // A face with no layout is not drawn: the hidden ones are left out here.
        const isl = this.islands.get(n.uv.key);
        for (const [face, pl] of Object.entries(isl?.layout.faces ?? {})) {
          if (!this.hidden?.get(n.name)?.has(face)) textureLayout[face] = { ...faceLayout(face, pl, isl.x, isl.y), ...(n.transparent ? { transparent: true } : {}) };
        }
      }
      const out = {
        id: String(++id),
        name: n.name,
        position: vec(n.pos),
        orientation: { x: tidy(n.quat.x), y: tidy(n.quat.y), z: tidy(n.quat.z), w: tidy(n.quat.w) },
        shape: {
          type: n.type,
          offset: vec(n.offset),
          stretch: vec(n.stretch),
          settings,
          textureLayout,
          unwrapMode: 'custom',
          visible: n.visible,
          doubleSided: n.doubleSided,
          shadingMode: n.shading,
        },
      };
      if (n.children.length) out.children = n.children.map(emit);
      return out;
    };
    return { nodes: this.roots.map(emit), format: this.format, lod: 'auto' };
  }

  /**
   * Pairs of parts declared as joined with `joins: [...]`: an edge joint (a blade hung by its top edge) that
   * the joint check cannot recognise for itself. The check still insists that the two run into one another.
   */
  declaredJoints() {
    const out = [];
    for (const n of this.nodes.values()) for (const other of n.joins) out.push([n.name, other]);
    return out;
  }

  /** Indented outline of the hierarchy, for docs and checks. */
  outline() {
    const lines = [];
    const rec = (n, d) => {
      const tag = n.piece ? ' (piece)' : n.type === 'none' ? ' (bone)' : n.type === 'quad' ? ' [quad]' : '';
      lines.push(`${'  '.repeat(d)}${n.name}${tag}`);
      n.children.forEach((c) => rec(c, d + 1));
    };
    this.roots.forEach((r) => rec(r, 0));
    return lines.join('\n');
  }
}
