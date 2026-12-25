import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {parse} from 'svelte/compiler';
const locales=JSON.parse(readFileSync('../resources/locales.json')).languages;
const catalogs=Object.fromEntries(locales.map(({miniApp:tag})=>[tag,JSON.parse(readFileSync(`src/locales/${tag}.json`))]));
test('mini-app titles cover the same delivery language set',()=>{
 const entries=JSON.parse(readFileSync('catalog.json','utf8'));
 for(const [id,entry] of Object.entries(entries)){
  assert.deepEqual(Object.keys(entry.names).sort(),locales.map(l=>l.miniApp).sort(),id);
  for(const name of Object.values(entry.names))assert.ok(name.trim(),id);
 }
});
test('all product languages have every message and identical interpolation arguments',()=>{
 for(const catalog of Object.values(catalogs)){
  assert.deepEqual(Object.keys(catalog).sort(),Object.keys(catalogs.en).sort());
  for(const [key,value] of Object.entries(catalog)){
   assert.ok(value.trim(),key);
   assert.deepEqual([...value.matchAll(/\{(\w+)\}/g)].map(m=>m[1]).sort(),[...catalogs.en[key].matchAll(/\{(\w+)\}/g)].map(m=>m[1]).sort(),key);
  }
 }
});
for(const name of ['Network','MachineInformation','Access','RemoteAccess','Downloads','DownloadPreparationPage','DownloadToolTrack','ComponentPreparationPanel','InlinePreparation','Management','MemberSpace','Nvr','Sheet','WatchedDirectories','LoginDevices','BackgroundJobs'])test(`${name} has translated copy and no hardcoded Chinese presentation`,()=>{
 const ast=parse(readFileSync(`src/${name}.svelte`,'utf8'),{modern:true});
 function visit(node,parent){
  if(!node||typeof node!=='object')return;
  if(node.type==='CallExpression'&&node.callee?.name==='t'&&node.arguments[0]?.type==='Literal')
   assert.ok(Object.hasOwn(catalogs.en,node.arguments[0].value),node.arguments[0].value);
  if(node.type==='Text')assert.ok(!/[\u3400-\u9fff]/u.test(node.data),node.data);
  if(node.type==='Literal'&&typeof node.value==='string'&&/[\u3400-\u9fff]/u.test(node.value)){
   const translated=parent?.type==='CallExpression'&&parent.callee?.name==='t';
   assert.ok(translated,`${name}: ${node.value}`);
  }
  for(const value of Object.values(node))if(Array.isArray(value))value.forEach(n=>visit(n,node));else if(value&&typeof value==='object')visit(value,node);
 }
 visit(ast);
});
