import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {createHash} from 'node:crypto';
import path from 'node:path';
const catalog=JSON.parse(readFileSync(new URL('../catalog.json',import.meta.url)));
test('camera compatibility is the complete pinned NVR catalog',()=>{
 const bytes=readFileSync(new URL('../src/go2rtc-camera-compatibility.json',import.meta.url),'utf8').replaceAll('\r\n','\n');
 assert.equal(createHash('sha256').update(bytes).digest('hex'),'a130bc4c9094517d8fd2420a356da634cab5521f63bbe4d5dddcaf5ddafb4d1d');
});
const languages=JSON.parse(readFileSync(new URL('../../resources/locales.json',import.meta.url))).languages.map(row=>row.miniApp).sort();
test('every catalog name and description covers product languages',()=>{
 for(const [id,metadata] of Object.entries(catalog)) {
  assert.deepEqual(Object.keys(metadata.names).sort(),languages,id);
  assert.deepEqual(Object.keys(metadata.descriptions).sort(),languages,id);
  assert.equal(metadata.description,metadata.descriptions.en,id);
  for(const text of Object.values(metadata.descriptions))assert.ok(typeof text==='string'&&text.trim()&&text.length<=2000,id);
 }
});
test('actual built descriptors retain the source translations',{skip:!process.env.MINI_CATALOG_TEST_OUTPUT},()=>{
 for(const [id,metadata] of Object.entries(catalog)) {
  const envelope=JSON.parse(readFileSync(path.join(process.env.MINI_CATALOG_TEST_OUTPUT,id,'latest.json')));
  const release=JSON.parse(envelope.payload);
  assert.deepEqual(release.catalog,metadata,id);
  assert.ok(!('catalogDescriptions' in release),'one metadata contract');
 }
});
