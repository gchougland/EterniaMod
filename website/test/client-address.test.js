import test from 'node:test';import assert from 'node:assert/strict';import http from 'node:http';import express from 'express';
import {clientAddress} from '../server/client-address.js';

// Same proxy setting as the live site: a real Express app reading real headers.
async function ask(headers){
 const app=express();app.set('trust proxy',1);app.get('/',(req,res)=>res.send(clientAddress(req)));
 const server=http.createServer(app);await new Promise(r=>server.listen(0,'127.0.0.1',r));
 try{return await (await fetch('http://127.0.0.1:'+server.address().port,{headers})).text();}finally{await new Promise(r=>server.close(r));}
}
test('two buyers behind the same Cloudflare address keep their own addresses',async()=>{
 for(const buyer of ['203.0.113.12','198.51.100.7','2001:db8::7'])
  assert.equal(await ask({'X-Forwarded-For':buyer+', 172.68.10.20','CF-Connecting-IP':buyer}),buyer);
});
test('Railway internal hops also resolve to the buyer',async()=>{
 assert.equal(await ask({'X-Forwarded-For':'203.0.113.12, 100.64.0.3','CF-Connecting-IP':'203.0.113.12'}),'203.0.113.12');
});
test('a visitor who skips Cloudflare cannot choose an address',async()=>{
 assert.equal(await ask({'X-Forwarded-For':'203.0.113.12','CF-Connecting-IP':'198.51.100.7'}),'203.0.113.12');
});
test('a broken Cloudflare header is ignored',async()=>{
 assert.equal(await ask({'X-Forwarded-For':'172.68.10.20','CF-Connecting-IP':'nonsense'}),'172.68.10.20');
});
