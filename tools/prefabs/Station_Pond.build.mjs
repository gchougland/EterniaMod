// Run with --tier=1..8 and optionally --shallow, then prefab_finalize for multi-cell blocks.
import { fileURLToPath } from 'node:url';
import { Prefab, Palette } from './prefab-builder.mjs';
import { lint } from './prefab-lint.mjs';

const tier = Number(process.argv.find(arg => arg.startsWith('--tier='))?.slice(7) ?? 1);
if (!Number.isInteger(tier) || tier < 1 || tier > 8) throw new Error('Choose a tier from 1 to 8');
const baseName = 'Station_Pond_T' + tier;
const pond = new Prefab({ name: baseName, anchor: [0, 0, 0] });
const bank = new Palette({ Soil_Grass: 4, Soil_Dirt: 1 }, { salt: 19 });
const bed = new Palette({ Rock_Stone_Cobble: 3, Rock_Stone_Cobble_Mossy: 1 }, { salt: 11 });
pond.carve([-3, 0, -3], [3, 3, 3]);
pond.box([-3, -2, -3], [3, -2, 3], bed);

// From the eastern approach the angler steps straight onto a short jetty. The bank encloses
// every source, including the two rounded western corners of the pool.
pond.each([-3, -1, -3], [3, -1, 3], (x, y, z) => {
  const dock = x >= 2 || (x >= 0 && z === 0);
  const water = !dock && x >= -2 && x <= 1 && Math.abs(z) <= 2 && !(x === -2 && Math.abs(z) === 2);
  if (water) {
    pond.set(x, y, z, 'Empty');
    pond.fluid(x, y, z, 'Water_Source');
  } else {
    pond.set(x, y, z, dock ? 'Wood_Softwood_Planks' : bank);
  }
});

pond.set(3, 0, -2, 'Eternia_Station_Board', { facing: 'east' });
pond.set(3, 0, 1, 'Eternia_Station_Stockpile');
pond.set(1, 0, 0, 'Eternia_Station_BaitTray');
for (const [x, z] of [[-3, -2], [-2, 2], [-1, 3]]) pond.set(x, 0, z, 'Plant_Reeds_Marsh');
for (const z of [-2, 2]) pond.set(2, 0, z, 'Wood_Softwood_Beam');

// Outfit the working dock first, then build an open-sided timber shelter on the opposite bank.
if (tier >= 2) {
  pond.set(3, 0, 3, 'Furniture_Tavern_Barrel');
  pond.box([-2, 0, -3], [0, 0, -3], 'Wood_Softwood_Fence');
}
if (tier >= 3) {
  for (const z of [-2, 2]) pond.set(2, 1, z, 'Deco_Lantern');
  pond.set(2, 0, -3, 'Furniture_Village_Crate');
}
if (tier >= 4) {
  for (const [x, z] of [[-3, -3], [-1, -3], [-3, -1]]) {
    pond.set(x, -1, z, 'Wood_Darkwood_Planks');
    pond.box([x, 0, z], [x, 2, z], 'Wood_Fir_Trunk');
  }
  pond.box([-3, 2, -3], [-1, 2, -3], 'Wood_Darkwood_Planks');
  pond.box([-3, 2, -3], [-3, 2, -1], 'Wood_Darkwood_Planks');
  pond.box([-3, 2, -1], [-1, 2, -1], 'Wood_Darkwood_Planks');
}
if (tier >= 5) pond.box([-3, 3, -3], [-1, 3, -1], 'Wood_Softwood_Planks');
if (tier >= 6) {
  pond.set(-2, 3, -2, 'Glass_Test_White');
  pond.set(-2, 2, -2, 'Deco_Lantern_Ceiling');
  pond.box([-3, 0, 0], [-3, 0, 1], 'Wood_Softwood_Fence', { facing: 'east' });
}
if (tier >= 7) {
  pond.box([-3, 3, -3], [-1, 3, -1], 'Rock_Stone_Brick');
  pond.box([-2, 3, -3], [-2, 3, -1], 'Glass_Test_White');
  pond.set(2, 0, 3, 'Furniture_Village_Crate');
}
if (tier >= 8) {
  for (const x of [-3, -1]) for (const z of [-3, -1]) pond.set(x, 3, z, 'Rock_Gold_Brick');
  for (const z of [-2, 2]) pond.set(2, 0, z, 'Rock_Gold_Brick');
  pond.set(-2, 2, -2, '*Furniture_Human_Ruins_Lantern_Ceiling_State_Definitions_Cyan');
}

// A one-block-deep plot has room for the pond bed at ground level. Raise the basin and
// all three interactions together, then provide a step up from the eastern approach.
const shallow = process.argv.includes('--shallow');
const name = baseName + (shallow ? '_Shallow' : '');
const station = shallow ? new Prefab({ name, anchor: [0, 0, 0] }).stamp(pond, [0, 1, 0]) : pond;
if (shallow) station.stairs([3, 0, 0], 'west', 1, 'Wood_Softwood_Stairs');

const problems = lint(station, { quiet: true });
if (problems.length) throw new Error(problems.join('\n'));
station.save(fileURLToPath(new URL('../../src/main/resources/Server/Prefabs/EterniaMod/Stations/' + name + '.prefab.json', import.meta.url)));
