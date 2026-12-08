// Minimal PNG writer and reader (8-bit RGB/RGBA, non-interlaced). Files are written as bytes.
import fs from 'node:fs';
import zlib from 'node:zlib';

const CRC_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    t[n] = c >>> 0;
  }
  return t;
})();
const crc32 = (buf) => {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i++) c = CRC_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
};
const chunk = (type, data) => {
  const head = Buffer.alloc(8);
  head.writeUInt32BE(data.length, 0);
  head.write(type, 4, 'ascii');
  const crc = Buffer.alloc(4);
  crc.writeUInt32BE(crc32(Buffer.concat([head.subarray(4), data])), 0);
  return Buffer.concat([head, data, crc]);
};

/** rgba: Uint8Array of width * height * 4, row-major, top row first. */
export function encodePng(width, height, rgba) {
  const stride = width * 4;
  const raw = Buffer.alloc((stride + 1) * height);
  for (let y = 0; y < height; y++) {
    raw[y * (stride + 1)] = 0; // filter: none
    Buffer.from(rgba.buffer, rgba.byteOffset + y * stride, stride).copy(raw, y * (stride + 1) + 1);
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0);
  ihdr.writeUInt32BE(height, 4);
  ihdr[8] = 8; // bit depth
  ihdr[9] = 6; // colour type RGBA
  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    chunk('IHDR', ihdr),
    chunk('IDAT', zlib.deflateSync(raw, { level: 9 })),
    chunk('IEND', Buffer.alloc(0)),
  ]);
}
export const writePng = (file, width, height, rgba) => fs.writeFileSync(file, encodePng(width, height, rgba));

/**
 * Decodes a non-interlaced PNG to { width, height, rgba }: RGBA, RGB, grey and grey with alpha at 8 or 16 bits
 * (16 is cut to its high byte), and palette images of 1 to 8 bits with their transparency. That is every texture
 * vanilla ships: about 6% of its model textures are palette images. Interlaced files are refused by name.
 */
export function decodePng(buf) {
  let pos = 8;
  let width = 0;
  let height = 0;
  let colorType = 6;
  let depth = 8;
  let palette = null;
  let trns = null;
  const idat = [];
  while (pos < buf.length) {
    const len = buf.readUInt32BE(pos);
    const type = buf.toString('ascii', pos + 4, pos + 8);
    const data = buf.subarray(pos + 8, pos + 8 + len);
    if (type === 'IHDR') {
      width = data.readUInt32BE(0);
      height = data.readUInt32BE(4);
      depth = data[8];
      colorType = data[9];
      const known = colorType === 3 ? [1, 2, 4, 8].includes(depth) : [0, 2, 4, 6].includes(colorType) && (depth === 8 || depth === 16);
      if (!known || data[12] !== 0) throw new Error(`unsupported PNG format (bit depth ${depth}, colour type ${colorType}${data[12] ? ', interlaced' : ''})`);
    } else if (type === 'PLTE') palette = data;
    else if (type === 'tRNS') trns = data;
    else if (type === 'IDAT') idat.push(data);
    else if (type === 'IEND') break;
    pos += 12 + len;
  }
  if (colorType === 3 && !palette) throw new Error('unsupported PNG format (a palette image with no palette)');
  const channels = { 0: 1, 2: 3, 3: 1, 4: 2, 6: 4 }[colorType];
  const bpp = Math.max(1, (channels * depth) >> 3); // bytes a filter looks back
  const stride = Math.ceil((width * channels * depth) / 8);
  const raw = zlib.inflateSync(Buffer.concat(idat));
  const out = new Uint8Array(width * height * 4);
  const prev = new Uint8Array(stride);
  const cur = new Uint8Array(stride);
  for (let y = 0; y < height; y++) {
    const f = raw[y * (stride + 1)];
    for (let i = 0; i < stride; i++) {
      const x = raw[y * (stride + 1) + 1 + i];
      const a = i >= bpp ? cur[i - bpp] : 0;
      const b = prev[i];
      const c = i >= bpp ? prev[i - bpp] : 0;
      let v;
      if (f === 0) v = x;
      else if (f === 1) v = x + a;
      else if (f === 2) v = x + b;
      else if (f === 3) v = x + ((a + b) >> 1);
      else {
        const p = a + b - c;
        const pa = Math.abs(p - a);
        const pb = Math.abs(p - b);
        const pc = Math.abs(p - c);
        v = x + (pa <= pb && pa <= pc ? a : pb <= pc ? b : c);
      }
      cur[i] = v & 0xff;
    }
    const wide = depth === 16 ? 2 : 1; // bytes a sample; the high byte comes first
    // tRNS on an image without alpha names one colour as clear, two bytes a sample whatever the depth.
    const keyed = (x, count) => {
      if (!trns || trns.length < count * 2) return false;
      for (let k = 0; k < count; k++) {
        const at = (x * channels + k) * wide;
        if (cur[at + wide - 1] !== trns[k * 2 + 1] || (wide === 2 && cur[at] !== trns[k * 2])) return false;
      }
      return true;
    };
    for (let x = 0; x < width; x++) {
      const o = (y * width + x) * 4;
      if (colorType === 6 || colorType === 2) {
        out[o] = cur[x * channels * wide];
        out[o + 1] = cur[(x * channels + 1) * wide];
        out[o + 2] = cur[(x * channels + 2) * wide];
        out[o + 3] = colorType === 6 ? cur[(x * 4 + 3) * wide] : keyed(x, 3) ? 0 : 255;
      } else if (colorType === 3) {
        const index = depth === 8 ? cur[x] : (cur[(x * depth) >> 3] >> (8 - depth - ((x * depth) & 7))) & ((1 << depth) - 1);
        out[o] = palette[index * 3] ?? 0;
        out[o + 1] = palette[index * 3 + 1] ?? 0;
        out[o + 2] = palette[index * 3 + 2] ?? 0;
        out[o + 3] = trns && index < trns.length ? trns[index] : 255;
      } else {
        const grey = cur[x * channels * wide];
        out[o] = grey;
        out[o + 1] = grey;
        out[o + 2] = grey;
        out[o + 3] = colorType === 4 ? cur[(x * 2 + 1) * wide] : keyed(x, 1) ? 0 : 255;
      }
    }
    prev.set(cur);
  }
  return { width, height, rgba: out };
}
