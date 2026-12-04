// Fishing Pond, starter tier. Run with Node, then prefab_finalize this file for the board and bait trough fillers.
import { fileURLToPath } from 'node:url';
import { Prefab, Palette } from './prefab-builder.mjs';
import { lint } from './prefab-lint.mjs';

const pond = new Prefab({ name: 'Station_Pond_T1', anchor: [0, 0, 0] });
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

pond.set(3, 0, -1, 'Eternia_Station_Board', { facing: 'east' });
pond.set(3, 0, 1, 'Eternia_Station_Stockpile');
pond.set(1, 0, 0, 'Eternia_Station_Trough');
for (const [x, z] of [[-3, -2], [-2, 2], [-1, 3]]) pond.set(x, 0, z, 'Plant_Reeds_Marsh');
for (const z of [-2, 2]) pond.set(2, 0, z, 'Wood_Softwood_Beam');

// A one-block-deep plot has room for the pond bed at ground level. Raise the basin and
// all three interactions together, then provide a step up from the eastern approach.
const shallow = process.argv.includes('--shallow');
const name = shallow ? 'Station_Pond_T1_Shallow' : 'Station_Pond_T1';
const station = shallow ? new Prefab({ name, anchor: [0, 0, 0] }).stamp(pond, [0, 1, 0]) : pond;
if (shallow) station.stairs([3, 0, 0], 'west', 1, 'Wood_Softwood_Stairs');

const problems = lint(station, { quiet: true });
if (problems.length) throw new Error(problems.join('\n'));
station.save(fileURLToPath(new URL('../../src/main/resources/Server/Prefabs/EterniaMod/Stations/' + name + '.prefab.json', import.meta.url)));
