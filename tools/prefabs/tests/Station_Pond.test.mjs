import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

for (const shallow of [false, true]) {
  const name = 'Station_Pond_T1' + (shallow ? '_Shallow' : '');
  test(name + ' encloses its water within the available build height', () => {
    const path = new URL('../../../src/main/resources/Server/Prefabs/EterniaMod/Stations/' + name + '.prefab.json', import.meta.url);
    const { blocks, fluids } = JSON.parse(readFileSync(path, 'utf8'));
    const cells = new Map(blocks.map(b => [[b.x, b.y, b.z].join(','), b.name]));
    const sources = new Set(fluids.map(f => [f.x, f.y, f.z].join(',')));
    const waterY = shallow ? 0 : -1;
    assert.equal(Math.min(...blocks.map(b => b.y)), waterY - 1);
    assert.equal(sources.size, 16);
    for (const { x, y, z, name, level } of fluids) {
      assert.equal(y, waterY);
      assert.equal(name, 'Water_Source');
      assert.equal(level, 1);
      assert.equal(cells.get([x, y, z].join(',')), 'Empty');
      assert.match(cells.get([x, y - 1, z].join(',')), /^Rock_/);
      for (const [dx, dz] of [[1, 0], [-1, 0], [0, 1], [0, -1]]) {
        const adjacent = [x + dx, y, z + dz].join(',');
        if (!sources.has(adjacent)) assert.match(cells.get(adjacent), /^(Wood_|Soil_)/);
      }
    }
    if (shallow) assert.equal(cells.get('3,0,0'), 'Wood_Softwood_Stairs');
  });
}
