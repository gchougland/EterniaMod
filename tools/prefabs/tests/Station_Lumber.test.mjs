import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const server = new URL('../../../src/main/resources/Server/', import.meta.url);
const read = path => JSON.parse(readFileSync(new URL(path, server), 'utf8'));

test('all Lumber Yard milestones preserve the work area and tree clearing', () => {
  const station = read('EterniaMod/Production/Professions/Lumberjack.json').Station;
  assert.equal(station.Prefabs.length, 8);
  const layouts = new Set();
  for (const path of station.Prefabs) {
    const { blocks } = read(`Prefabs/${path}.prefab.json`);
    const cells = new Map(blocks.map(({ x, y, z, name }) => [`${x},${y},${z}`, name]));
    assert.equal(cells.size, 343, path);
    for (let x = -3; x <= 3; x++)
      for (let y = -1; y <= 5; y++)
        for (let z = -3; z <= 3; z++) assert.ok(cells.has(`${x},${y},${z}`), path);
    assert.equal(cells.get('0,0,0'), 'Eternia_Station_ChoppingBlock');
    assert.equal(cells.get('3,0,-2'), 'Eternia_Station_Board');
    assert.equal(cells.get('3,0,1'), 'Eternia_Station_Stockpile');
    for (let y = 0; y <= 1; y++)
      for (let x = 1; x <= 3; x++) assert.equal(cells.get(`${x},${y},0`), 'Empty', path);
    for (let z = 0; z <= 3; z++)
      for (let y = 0; y <= 5; y++) assert.equal(cells.get(`-2,${y},${z}`), 'Empty', path);
    layouts.add(JSON.stringify([...cells].sort()));
  }
  assert.equal(layouts.size, 8);
});
