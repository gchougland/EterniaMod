import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import {config} from '../server/config.js';
import {RANK_IDS,REWARDS,rankContents} from '../web/js/ranks.js';

// The website may be tested without the game beside it; the repository always has both.
const game=new URL('../../src/main/resources/Server/EterniaMod/Ranks/rewards.json',import.meta.url);
const catalog=new URL('../web/media/catalog/',import.meta.url);

test('the pictured rank rewards match what the game gives',{skip:!fs.existsSync(game)},()=>{
 const ranks=JSON.parse(fs.readFileSync(game,'utf8')).Ranks;
 assert.deepEqual(Object.keys(ranks).sort(),[...RANK_IDS].sort());
 for(const rank of RANK_IDS)assert.deepEqual(REWARDS[rank].map(r=>[r[0],r[3]||1]),ranks[rank].filter(r=>r.content).map(r=>[r.content,r.quantity||1]),rank);
});

test('every pet, mount, wearable and house in a rank has its own picture',()=>{
 for(const rank of RANK_IDS)for(const item of rankContents(rank)){
  const [kind,id]=item.id.slice(8).split('/');
  if(!['title','voucher'].includes(kind))assert.ok(fs.existsSync(new URL(kind+'/'+id+'.png',catalog)),item.id);
 }
});

test('a ladder rank also shows the ranks below it, and Founder and Eternal only themselves',()=>{
 assert.deepEqual([...new Set(rankContents('cosmic').map(i=>i.from))],[null,'celestial','starborn','wanderer']);
 assert.ok(rankContents('founder').every(i=>i.from===null));assert.ok(rankContents('eternal').every(i=>i.from===null));
});

test('every rank is on sale unless Founder only sales are asked for',()=>{
 const env={LOCAL_FIXTURES:'true'};
 assert.equal(config(env).founderOnly,false);
 assert.equal(config({...env,TEBEX_FOUNDER_ONLY:'true'}).founderOnly,true);
});
