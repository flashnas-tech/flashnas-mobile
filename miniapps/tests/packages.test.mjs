import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {createHash} from 'node:crypto';
import {execFileSync} from 'node:child_process';
import {buildSync} from 'esbuild';
const output=process.env.MINI_OUTPUT||'dist';
const ids=Object.keys(JSON.parse(readFileSync('embedded-version.json')).apps);
for(const id of ids)test(`${id}: complete standalone package and shared imports`,()=>{
 const envelope=JSON.parse(readFileSync(`${output}/${id}/latest.json`));
 assert.deepEqual(Object.keys(envelope),['payload']);
 const release=JSON.parse(envelope.payload);assert.equal(release.app.id,id);
 assert.equal(release.preview,(id==='management'&&process.env.MINI_MANAGEMENT_PREVIEW==='1')||(id==='nvr'&&process.env.MINI_NVR_PREVIEW==='1'));
 for(const bundle of [release.app,release.ui]){
  const base=`${output}/${bundle.id}/${bundle.version}`;
  const entries=execFileSync('/usr/bin/unzip',['-Z1',`${base}/bundle.zip`],{encoding:'utf8'}).trim().split('\n').sort();
  assert.deepEqual(entries,bundle.files.map(f=>f.path).sort());
  for(const f of bundle.files){const bytes=readFileSync(`${base}/files/${f.path}`);assert.equal(bytes.length,f.size);assert.equal(createHash('sha256').update(bytes).digest('hex'),f.sha256);assert.ok(!f.path.split('/').includes('..'))}
 }
});

function importsOf(bundle, path, sharedId) {
  const contents = readFileSync(`${output}/${bundle.id}/${bundle.version}/files/${path}`, 'utf8');
  // Parse actual module specifiers, including dynamic imports, without resolving the virtual shared/ path.
  const {metafile} = buildSync({
    stdin: {contents}, bundle: true, external: ['*'], write: false, format: 'esm', metafile: true,
  });
  const prefix = bundle.id === sharedId ? './' : './shared/';
  return new Set(metafile.inputs['<stdin>'].imports.map(({path: specifier}) => {
    assert.ok(specifier.startsWith(prefix), `${bundle.id}/${path}: unexpected import ${specifier}`);
    return `${sharedId}/${specifier.slice(prefix.length)}`;
  }));
}

test('all shared JavaScript is reachable from the delivered entry points', () => {
  // The shared bundle is built once for the suite. A single app uses only part of it.
  const graph = new Map();
  let shared;
  for (const id of ids) {
    const release = JSON.parse(JSON.parse(readFileSync(`${output}/${id}/latest.json`)).payload);
    shared ??= release.ui;
    assert.deepEqual(release.ui, shared);
    const names = [];
    for (const bundle of [release.app, shared]) {
      for (const {path} of bundle.files.filter(file => file.path.endsWith('.js'))) {
        const name = `${bundle.id}/${path}`;
        names.push(name);
        if (!graph.has(name)) graph.set(name, importsOf(bundle, path, shared.id));
        assert.deepEqual(new Set(release.assetGraph[name]), graph.get(name), name);
      }
    }
    assert.deepEqual(Object.keys(release.assetGraph).sort(), names.sort());
  }

  const reachable = new Set(ids.map(id => `${id}/main.js`));
  for (const name of reachable) {
    assert.ok(graph.has(name), 'missing dependency: ' + name);
    for (const dependency of graph.get(name)) reachable.add(dependency);
  }
  assert.deepEqual(reachable, new Set(graph.keys()), 'obsolete chunks must not accumulate');
});
