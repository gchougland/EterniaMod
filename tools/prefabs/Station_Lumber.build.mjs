// Generate the starter Lumber Yard, then run prefab_finalize for the noticeboard fillers.
import { fileURLToPath } from 'node:url';
import { Palette, Prefab } from './prefab-builder.mjs';
import { lint } from './prefab-lint.mjs';

const yard = new Prefab({ name: 'Station_Lumber_T1', anchor: [0, 0, 0] });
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

const problems = lint(yard, { quiet: true });
if (problems.length) throw new Error(problems.join('\n'));
yard.save(fileURLToPath(new URL('../../src/main/resources/Server/Prefabs/EterniaMod/Stations/Station_Lumber_T1.prefab.json', import.meta.url)));
