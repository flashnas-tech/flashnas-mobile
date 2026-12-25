import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {buildVersions} from '../scripts/build-versions.mjs';
const config={version:'1.1.0',apps:{nvr:{version:'1.1.1'},management:{version:'1.1.2'}}};
test('camera release description identifies the configured version',()=>{
 const {nvr}=JSON.parse(readFileSync(new URL('../embedded-version.json',import.meta.url))).apps;
 assert.deepEqual(nvr.description.match(/\b\d+\.\d+\.\d+\b/g),[nvr.version]);
});
test('independent publication keeps the embedded shared UI version',()=>{
 const embedded=buildVersions(config,{});
 const single=buildVersions(config,{MINI_APP_ID:'nvr',MINI_VERSION:'1.1.1'});
 assert.equal(single.shared,embedded.shared);assert.equal(single.app('nvr'),embedded.app('nvr'));
 assert.equal(single.app('management'),'1.1.2');
});
test('explicit whole-suite test override stays separate from individual delivery',()=>{
 const suite=buildVersions(config,{MINI_VERSION:'2.0.0'});
 assert.equal(suite.shared,'2.0.0');assert.equal(suite.app('nvr'),'2.0.0');
 assert.throws(()=>buildVersions(config,{MINI_APP_ID:'nvr',MINI_VERSION:'1.0.63'}));
 assert.throws(()=>buildVersions({...config,version:'1.0.63'},{MINI_APP_ID:'nvr',MINI_VERSION:'1.1.1'}));
});
