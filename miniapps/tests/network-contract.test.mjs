import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
const read=name=>readFileSync(new URL(name,import.meta.url),'utf8');
test('network delivery has stable identity, real bridge and no backend plugin requirement',()=>{
 const catalog=JSON.parse(read('../catalog.json'));
 assert.equal(catalog.network.names.zh,'网络共享');
 assert.deepEqual(catalog.network.modules,[]);
 assert.equal(catalog.nvr.names.zh,'摄像头');
 assert.equal(catalog.access.names.zh,'连接与访问');
 const page=read('../src/Network.svelte');
 assert.ok(page.includes("offlineQuery('network.sharing')"));
 assert.ok(!page.includes('192.168.'));
 assert.ok(!page.includes('fetch('));
 for(const locale of ['zh','en','de']) {
  const messages=JSON.parse(read(`../src/locales/${locale}.json`));
  for(const [,key] of page.matchAll(/t\('([^']+)'\)/g)) assert.ok(messages[key],`${locale}: ${key}`);
 }
});
