// Generate one Lumber Yard tier, then run prefab_finalize for the noticeboard fillers.
import { fileURLToPath } from 'node:url';
import { Palette, Prefab } from './prefab-builder.mjs';
import { lint } from './prefab-lint.mjs';

const tier = Number(process.argv.find(arg => arg.startsWith('--tier='))?.slice(7) ?? 1);
if (!Number.isInteger(tier) || tier < 1 || tier > 8) throw new Error('Expected --tier=1 through --tier=8');
const name = `Station_Lumber_T${tier}`;
const yard = new Prefab({ name, anchor: [0, 0, 0] });
const grass = new Palette({ Soil_Grass: 5, Soil_Dirt: 1 }, { salt: 22 });
yard.carve([-3, 0, -3], [3, 5, 3]);
yard.each([-3, -1, -3], [3, -1, 3], (x, y, z) => {
  const workFloor = Math.abs(z) <= 1 && x >= -1;
  yard.set(x, y, z, workFloor ? 'Soil_Pathway' : grass);
});

// Approach from the east between the board and stockpile. The west clearing is reserved for the falling tree.
yard.set(3, 0, -2, 'Eternia_Station_Board', { facing: 'east' });
yard.set(3, 0, 1, 'Eternia_Station_Stockpile');
yard.set(0, 0, 0, 'Eternia_Station_ChoppingBlock');

// A low stack of cut fir under a plank lean-to, with the cut ends facing the approach.
for (const z of [-3, -2]) yard.beam([-2, 0, z], [0, 0, z], 'Wood_Fir_Trunk');
yard.beam([-2, 1, -3], [0, 1, -3], 'Wood_Fir_Trunk');
for (const x of [-3, 1]) {
  yard.box([x, 0, -3], [x, 2, -3], 'Wood_Fir_Trunk');
  yard.box([x, 0, -2], [x, 1, -2], 'Wood_Fir_Trunk');
}
yard.box([-3, 3, -3], [1, 3, -3], 'Wood_Softwood_Planks');
yard.box([-3, 2, -2], [1, 2, -2], 'Wood_Softwood_Planks');
yard.beam([-1, 0, 3], [1, 0, 3], 'Wood_Birch_Trunk');
yard.set(2, 0, 3, 'Wood_Softwood_Beam');

// Expand the storage side first, then build up the shelter above the log stack.
if (tier >= 2) {
  yard.beam([-1, 0, 2], [1, 0, 2], 'Wood_Oak_Trunk');
  yard.beam([-1, 1, 3], [1, 1, 3], 'Wood_Birch_Trunk');
}
if (tier >= 3) {
  yard.box([0, -1, -1], [3, -1, 1], 'Rock_Stone_Cobble');
  yard.set(2, 0, 2, 'Furniture_Village_Crate');
}
if (tier >= 4) {
  for (const x of [-1, 2]) yard.box([x, 0, 3], [x, 2, 3], 'Wood_Cedar_Trunk');
  yard.beam([-1, 3, 3], [2, 3, 3], 'Wood_Cedar_Trunk');
}
if (tier >= 5) {
  yard.box([-3, 3, -3], [1, 3, -3], 'Wood_Redwood_Trunk');
  yard.box([-3, 4, -3], [1, 4, -3], 'Rock_Sandstone_Red_Brick_Roof');
  yard.box([-3, 3, -2], [1, 3, -2], 'Rock_Sandstone_Red_Brick_Roof');
}
if (tier >= 6) {
  for (const x of [-3, 1]) yard.box([x, 0, -3], [x, 2, -3], 'Rock_Stone_Brick');
  yard.box([-1, 4, 2], [2, 4, 3], 'Wood_Softwood_Planks');
  yard.set(2, 3, 2, 'Deco_Lantern_Ceiling');
}
if (tier >= 7) {
  for (const x of [-3, 1]) yard.set(x, 4, -3, 'Rock_Stone_Brick_Decorative');
  yard.beam([-3, 5, -3], [1, 5, -3], 'Wood_Stormbark_Trunk');
  yard.beam([-1, 3, 3], [2, 3, 3], 'Wood_Stormbark_Trunk');
}
if (tier >= 8) {
  for (const x of [-3, 1]) yard.set(x, 5, -3, 'Rock_Gold_Brick');
  yard.beam([-2, 1, -3], [0, 1, -3], 'Wood_Amber_Trunk');
  yard.box([-1, 4, 2], [2, 4, 3], 'Rock_Stone_Brick_Smooth');
  for (const x of [-1, 2]) yard.set(x, 4, 3, 'Rock_Gold_Brick');
}

const problems = lint(yard, { quiet: true });
if (problems.length) throw new Error(problems.join('\n'));
yard.save(fileURLToPath(new URL(`../../src/main/resources/Server/Prefabs/EterniaMod/Stations/${name}.prefab.json`, import.meta.url)));
