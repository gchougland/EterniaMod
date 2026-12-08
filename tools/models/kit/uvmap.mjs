// Labelled UV map: the texture sheet enlarged, every island numbered, and a legend beside it that names
// each island, says how many parts share it, and gives its size in texels. For whoever paints the model.
const FONT = {
  A: '010101111101101', B: '110101110101110', C: '011100100100011', D: '110101101101110', E: '111100110100111',
  F: '111100110100100', G: '011100101101011', H: '101101111101101', I: '111010010010111', J: '001001001101010',
  K: '101101110101101', L: '100100100100111', M: '101111111101101', N: '110101101101101', O: '010101101101010',
  P: '110101110100100', Q: '010101101111011', R: '110101110101101', S: '011100010001110', T: '111010010010010',
  U: '101101101101111', V: '101101101101010', W: '101101111111101', X: '101101010101101', Y: '101101010010010',
  Z: '111001010100111', 0: '111101101101111', 1: '010110010010111', 2: '110001010100111', 3: '110001010001110',
  4: '101101111001001', 5: '111100110001110', 6: '011100110101010', 7: '111001010010010', 8: '010101010101010',
  9: '010101011001110', '-': '000000111000000', ' ': '000000000000000', '.': '000000000000010', ':': '000010000010000',
};

export function drawUvMap(sheet, texture, { scale = 3, dot = 2 } = {}) {
  const lines = sheet.islands.map((isl, i) => {
    const n = String(i + 1).padStart(2, ' ');
    const shared = isl.users.length > 1 ? ` X${isl.users.length}` : '';
    return `${n} ${isl.key.toUpperCase()}${shared}  ${isl.w}X${isl.h}`;
  });
  const charW = 4 * dot;
  const lineH = 6 * dot + 2;
  const pad = 12;
  const legendW = pad * 2 + Math.max(...lines.map((l) => l.length)) * charW;
  const W = sheet.width * scale + legendW;
  const H = Math.max(sheet.height * scale, pad * 2 + lines.length * lineH);
  const px = new Uint8Array(W * H * 4);
  const put = (x, y, c) => {
    if (x < 0 || y < 0 || x >= W || y >= H) return;
    const i = (y * W + x) * 4;
    px[i] = c[0];
    px[i + 1] = c[1];
    px[i + 2] = c[2];
    px[i + 3] = 255;
  };
  const rect = (x0, y0, w, h, c) => {
    for (let y = y0; y < y0 + h; y++) for (let x = x0; x < x0 + w; x++) put(x, y, c);
  };
  const text = (str, x0, y0, c) => {
    [...str].forEach((ch, k) => {
      const g = FONT[ch] ?? FONT['-'];
      for (let r = 0; r < 5; r++) for (let q = 0; q < 3; q++) if (g[r * 3 + q] === '1') rect(x0 + k * charW + q * dot, y0 + r * dot, dot, dot, c);
    });
  };
  rect(0, 0, W, H, [34, 36, 42]);
  // The sheet, enlarged. Empty texels stay as background.
  for (let y = 0; y < sheet.height; y++) for (let x = 0; x < sheet.width; x++) {
    const i = (y * sheet.width + x) * 4;
    if (texture[i + 3]) rect(x * scale, y * scale, scale, scale, [texture[i], texture[i + 1], texture[i + 2]]);
  }
  // A number on every island, on a dark tab so it reads on any colour.
  sheet.islands.forEach((isl, i) => {
    const label = String(i + 1);
    const x = isl.x * scale + 2;
    const y = isl.y * scale + 2;
    rect(x, y, label.length * charW + 3, 5 * dot + 4, [20, 21, 26]);
    text(label, x + 2, y + 2, [255, 255, 255]);
  });
  lines.forEach((l, i) => text(l, sheet.width * scale + pad, pad + i * lineH, [222, 224, 230]));
  return { width: W, height: H, rgba: px };
}
