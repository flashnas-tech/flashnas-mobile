import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync,writeFileSync,readdirSync,mkdtempSync,existsSync,realpathSync,mkdirSync,symlinkSync} from 'node:fs';
import {execFileSync,spawnSync} from 'node:child_process';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {activeMiniApps} from '../scripts/embedded-manifest.mjs';
const source=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const root=path.resolve(source,'..');
const delivery=JSON.parse(readFileSync(path.join(source,'delivery.json')));
const versions=JSON.parse(readFileSync(path.join(source,'embedded-version.json')));
const testground=process.env.MINI_TEST_OUTPUT||path.join(root,'native/work/miniapp-tests');mkdirSync(testground,{recursive:true});
const active=activeMiniApps(delivery,versions);
test('archive writer retains its exact inventory and refuses empty or linked inputs',()=>{
 const work=mkdtempSync(path.join(testground,'mini-archive-'));
 const input=path.join(work,'files');mkdirSync(input);
 const python=path.join(root,'.venv',process.platform==='win32'?'Scripts/python.exe':'bin/python');
 const run=name=>spawnSync(python,['-B',path.join(source,'scripts/archive.py'),input,path.join(work,name)],{encoding:'utf8'});
 assert.match(run('empty.zip').stderr,/Empty mini-app input/);
 writeFileSync(path.join(input,'main.js'),'abc');
 const first=run('first.zip'),second=run('second.zip');
 assert.equal(first.status,0,first.stderr);assert.equal(second.status,0,second.stderr);
 assert.deepEqual(JSON.parse(first.stdout),[{path:'main.js',size:3,sha256:'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad'}]);
 assert.deepEqual(readFileSync(path.join(work,'first.zip')),readFileSync(path.join(work,'second.zip')));
 assert.notEqual(run('first.zip').status,0);
 const sibling=path.join(work,'sibling');mkdirSync(sibling);
 symlinkSync(sibling,path.join(input,'linked'),process.platform==='win32'?'junction':'dir');
 assert.match(run('linked.zip').stderr,/Symlink in mini-app input/);
 assert.equal(existsSync(path.join(work,'linked.zip')),false);
});
test('embedded selection follows delivery manifest and rejects ambiguous sets',()=>{
 assert.deepEqual(active,['access','download','nvr','network','management','sync']);
 const catalog=JSON.parse(readFileSync(path.join(source,'catalog.json')));
 assert.deepEqual(Object.keys(catalog).sort(),[...active].sort());
 assert.deepEqual(Object.keys(versions.apps).sort(),[...active].sort());
 for(const extra of [{optional:['extra']},{deferred:{extra:{}}}]) {
  const candidate={miniApps:{...delivery.miniApps,...extra}};
  assert.throws(()=>activeMiniApps(candidate,{...versions,apps:{...versions.apps,extra:{version:'1.0.0'}}}));
 }
 for(const ids of [[],['access','access'],[...active,'unknown'],active.slice(1)]) {
  assert.throws(()=>activeMiniApps({...delivery,miniApps:{...delivery.miniApps,ids}},versions));
 }
});
test('a full build refuses leftover non-default descriptors without removing them',()=>{
 const out=mkdtempSync(path.join(testground,'mini-stale-'));
 const stale=path.join(out,'retired','latest.json');
 mkdirSync(path.dirname(stale));writeFileSync(stale,'{}');
 const attempt=spawnSync(process.execPath,['scripts/build.mjs'],{cwd:source,encoding:'utf8',env:{...process.env,
  MINI_APP_ID:'',MINI_VERSION:'',MINI_OUTPUT:out,MINI_DELIVERY_CONTEXT:'',MINI_BUILD_MODE:'debug',MINI_PYTHON:''}});
 assert.notEqual(attempt.status,0);
 assert.match(attempt.stderr,/Unexpected mini-app output retired/);
 assert.equal(readFileSync(stale,'utf8'),'{}');
});
test('embedded artifacts and iOS preparation contain only defaults',()=>{
 const work=mkdtempSync(path.join(testground,'mini-embedded-case-'));
 console.log(`Retained embedded fixture: ${work}`);
 const python=process.env.MINI_PYTHON||path.join(root,'.venv',process.platform==='win32'?'Scripts/python.exe':'bin/python');
 const environment={...process.env,MINI_BUILD_MODE:'release',MINI_VERSION:'',MINI_SIGNING_KEY_FILE:'',MINI_PYTHON:python};
 delete environment.MINI_DELIVERY_CONTEXT;
 const build=spawnSync(process.execPath,['scripts/embed.mjs','--output',work],{cwd:source,env:environment,encoding:'utf8',maxBuffer:8*1024*1024});
 writeFileSync(path.join(work,'build.log'),build.stdout+build.stderr);
 assert.equal(build.status,0,`Embedded build failed; see ${work}/build.log`);
 const packages=path.join(work,'mini-apps');
 // Reproduce the incident: standalone CI passes MINI_VERSION, embedded does not.
 const standalone=path.join(work,'standalone');
 execFileSync(process.execPath,['scripts/build.mjs'],{cwd:source,env:{...environment,
  MINI_APP_ID:'management',MINI_VERSION:versions.apps.management.version,MINI_OUTPUT:standalone},stdio:'pipe'});
 const standaloneRelease=JSON.parse(JSON.parse(readFileSync(path.join(standalone,'management/latest.json'))).payload);
 const embeddedRelease=JSON.parse(JSON.parse(readFileSync(path.join(packages,'management/latest.json'))).payload);
 for(const key of ['app','ui','bridge','preview','catalog'])assert.deepEqual(standaloneRelease[key],embeddedRelease[key],`standalone/embedded ${key}`);
 assert.deepEqual(readdirSync(packages).sort(),[...active,'shared-ui'].sort());
 for(const id of active) {
  const envelope=JSON.parse(readFileSync(path.join(packages,id,'latest.json')));
  assert.deepEqual(Object.keys(envelope),['payload']);
  const release=JSON.parse(envelope.payload);
  assert.equal(release.app.id,id); assert.equal(release.app.version,versions.apps[id].version);
  assert.equal(release.ui.id,'shared-ui'); assert.equal(release.ui.version,versions.version);
 }
 execFileSync(python,['-c',`
import hashlib,io,json,sys,zipfile
from pathlib import Path
root=Path(sys.argv[1])
for descriptor in root.glob('*/latest.json'):
    release=json.loads(json.loads(descriptor.read_text())['payload'])
    for bundle in [release['app'],release['ui']]:
        with zipfile.ZipFile(root/bundle['id']/bundle['version']/'bundle.zip') as archive:
            assert len(archive.infolist())==len(bundle['files'])
            assert set(archive.namelist())=={f['path'] for f in bundle['files']}
            for f in bundle['files']:
                data=archive.read(f['path'])
                assert len(data)==f['size'] and hashlib.sha256(data).hexdigest()==f['sha256']
`,packages],{encoding:'utf8'});
 const prepare=path.join(root,'iosApp/scripts/prepare-mini-apps.py');
 const iosEnv={...environment,MINI_IOS_SOURCE:packages,MINI_IOS_VERSION_FILE:path.join(source,'embedded-version.json'),TARGET_BUILD_DIR:path.join(work,'ios'),UNLOCALIZED_RESOURCES_FOLDER_PATH:'Fixture.app'};
 const run=()=>spawnSync(python,[prepare],{env:iosEnv,encoding:'utf8',maxBuffer:1024*1024});
 const prepared=run();writeFileSync(path.join(work,'ios-prepare.log'),prepared.stdout+prepared.stderr);
 assert.equal(prepared.status,0,`iOS resource preparation failed; see ${work}/ios-prepare.log`);
 const installed=path.join(work,'ios/Fixture.app/MiniApps');
 assert.deepEqual(readdirSync(installed).sort(),[...active,'platform-symbols.json','shared-ui'].sort());
 const descriptor=path.join(packages,'access/latest.json');
 const original=readFileSync(descriptor,'utf8');
 const bad=JSON.parse(original); const invalid=JSON.parse(bad.payload); invalid.bridge=99; bad.payload=JSON.stringify(invalid);
 writeFileSync(descriptor,JSON.stringify(bad));
 const rejected=run();writeFileSync(path.join(work,'ios-invalid-descriptor.log'),rejected.stdout+rejected.stderr);
 assert.notEqual(rejected.status,0);
 assert.ok(existsSync(path.join(installed,'access/latest.json')));
 assert.notEqual(readFileSync(path.join(installed,'access/latest.json'),'utf8'),readFileSync(descriptor,'utf8'));
 writeFileSync(descriptor,original);
 const release=JSON.parse(JSON.parse(original).payload);
 const archive=path.join(packages,'access',release.app.version,'bundle.zip');
 execFileSync(python,['-c',`
import sys,zipfile
from pathlib import Path
p=Path(sys.argv[1])
with zipfile.ZipFile(p) as z: entries=[(i,z.read(i)) for i in z.infolist()]
with zipfile.ZipFile(p,'w') as z:
    for n,(i,data) in enumerate(entries): z.writestr(i, bytes([data[0]^1])+data[1:] if n==0 else data)
`,archive]);
 const corrupt=run();writeFileSync(path.join(work,'ios-invalid-hash.log'),corrupt.stdout+corrupt.stderr);
 assert.notEqual(corrupt.status,0);
 assert.equal(readFileSync(path.join(installed,'access/latest.json'),'utf8'),original);
 const gradle=readFileSync(path.join(root,'androidApp/build.gradle.kts'),'utf8');
 // The same checkout must supply the mini-app build, version list and delivery manifest.
 assert.ok(gradle.includes('val miniPages = rootProject.file("miniapps")'));
 assert.ok(gradle.includes('workingDir(miniPages)'));
 assert.ok(gradle.includes('inputs.file(miniPages.resolve("delivery.json"))'));
});


for(const id of ['access','network','sync'])test(`${id}: standalone release produces exactly three validated objects without a signing key`,()=>{
 const work=realpathSync(mkdtempSync(path.join(testground,'mini-release-case-')));
 const context={brandId:'flashnas',productId:'flashnas',target:'any',buildMode:'release'};
 const environment={...process.env,MINI_BUILD_MODE:'release',MINI_VERSION:'1.0.0',MINI_APP_ID:id,MINI_OUTPUT:work,MINI_SIGNING_KEY_FILE:'',MINI_DELIVERY_CONTEXT:JSON.stringify(context)};
 const build=spawnSync(process.execPath,['scripts/build.mjs'],{cwd:source,env:environment,encoding:'utf8'});
 writeFileSync(path.join(work,'build.log'),build.stdout+build.stderr);
 assert.equal(build.status,0,`Build failed: ${work}/build.log`);
 assert.equal(existsSync(path.join(work,'public-key.txt')),false);
 const python=path.join(root,'.venv',process.platform==='win32'?'Scripts/python.exe':'bin/python');
 const result=execFileSync(python,['-c',`
import json,sys
sys.path.insert(0,sys.argv[1])
from miniapp_validation import validate_release
v=validate_release(sys.argv[2],identity=sys.argv[4],version='1.0.0',shared_id='shared-ui',delivery=json.loads(sys.argv[3]))
assert len(v['artifacts'])==3
assert v['scope']=='sha256-descriptor-and-consumer-bundles'
print(json.dumps({'passed':True,'artifacts':[str(p) for p in v['artifacts']]}))
`,path.join(root,'tools'),work,JSON.stringify(context),id],{encoding:'utf8'});
 assert.equal(JSON.parse(result).passed,true);
 console.log(`Retained standalone release fixture: ${work}`);
});

test('FlashNAS release embeds the same delivery metadata and bytes as standalone mini-apps',()=>{
 const work=mkdtempSync(path.join(testground,'flashnas-release-'));
 const product=delivery;
 const env={...process.env,MINI_BUILD_MODE:'release',MINI_VERSION:''};
 delete env.MINI_EMBED_REPOSITORY;
 delete env.MINI_DELIVERY_CONTEXT;
 const expected={productId:'flashnas',brandId:'flashnas',target:'any',buildMode:'release'};
 execFileSync(process.execPath,['scripts/embed.mjs','--output',work],{cwd:source,env,stdio:'pipe'});
 const embedded=path.join(work,'mini-apps');
 const ids=activeMiniApps(product,versions);
 assert.deepEqual(readdirSync(embedded).sort(),[...ids,'shared-ui'].sort());
 for (const id of ids) {
  const descriptor=JSON.parse(JSON.parse(readFileSync(path.join(embedded,id,'latest.json'))).payload);
  assert.deepEqual(descriptor.delivery,expected);
  assert.equal(descriptor.preview,false);
  assert.equal(descriptor.app.version,versions.apps[id].version);
  assert.equal(descriptor.ui.version,versions.version);
 }
 const id=ids[0],other=path.join(work,'standalone');
 execFileSync(process.execPath,['scripts/build.mjs'],{cwd:source,stdio:'pipe',env:{...env,
  MINI_APP_ID:id,MINI_VERSION:versions.apps[id].version,MINI_OUTPUT:other,MINI_DELIVERY_CONTEXT:JSON.stringify(expected)}});
 for(const file of [id+'/latest.json',id+'/'+versions.apps[id].version+'/bundle.zip','shared-ui/'+versions.version+'/bundle.zip']){
  assert.deepEqual(readFileSync(path.join(embedded,file)),readFileSync(path.join(other,file)),file);
 }
});
