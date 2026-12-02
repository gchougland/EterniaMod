// Rebuild the Log Cabin doorstep module from the project root, with no external assets or packages.
import { writeFileSync } from 'node:fs';
const blocks=[];
const put=(x,y,z,name,fields={})=>blocks.push({x,y,z,name,...fields});
for(let z=-2;z<=2;z++) for(let x=-1;x<=1;x++) put(x,0,z,'Wood_Hardwood_Planks');
put(-2,0,0,'Wood_Hardwood_Planks'); // Meets the east-facing doorway.
for(let z=-1;z<=1;z++) put(2,0,z,'Wood_Hardwood_Stairs',{rotation:1});
for(const z of [-2,2]) {
  put(-1,1,z,'Wood_Darkwood_Beam');
  put(0,1,z,'Wood_Darkwood_Fence');
  put(1,1,z,'Wood_Darkwood_Beam');
}
put(1,2,-2,'Deco_Lantern',{support:15});
blocks.sort((a,b)=>a.y-b.y||a.z-b.z||a.x-b.x);
const prefab={version:8,blockIdVersion:11,anchorX:0,anchorY:0,anchorZ:0,blocks};
writeFileSync(new URL('../src/main/resources/Server/Prefabs/EterniaMod/Props/Log_Cabin_Porch.prefab.json',import.meta.url),JSON.stringify(prefab,null,2)+'\n');
