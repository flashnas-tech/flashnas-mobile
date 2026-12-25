import {realpath,readFile,mkdir,copyFile,mkdtemp,rm,rename} from 'node:fs/promises';
import {execFileSync} from 'node:child_process';
import {tmpdir} from 'node:os';
import path from 'node:path';
import {fileURLToPath} from 'node:url';
import {activeMiniApps} from './embedded-manifest.mjs';

const root=path.resolve(path.dirname(fileURLToPath(import.meta.url)),'..');
const args=process.argv.slice(2);
if(args.length!==2||args[0]!=='--output')throw Error('Usage: yarn build:embedded --output <generated-assets-directory>');
const output=path.resolve(args[1]);
const versions=JSON.parse(await readFile(path.join(root,'embedded-version.json'),'utf8'));
const delivery=JSON.parse(await readFile(path.join(root,'delivery.json'),'utf8'));
const ids=activeMiniApps(delivery,versions);
const version=process.env.MINI_VERSION||versions.version;
const work=await mkdtemp(path.join(await realpath(tmpdir()),'mini-embedded-'));
try {
 const pinned=process.env.MINI_EMBED_REPOSITORY;
 const repository=pinned?path.resolve(pinned):path.join(work,'repository');
 const releaseBuild=process.env.MINI_BUILD_MODE==='release';
 if(!pinned){
  const env={...process.env,MINI_APP_ID:'',MINI_OUTPUT:repository};
  execFileSync(process.execPath,['scripts/build.mjs'],{cwd:root,stdio:'inherit',env});
 }
 if(pinned || releaseBuild){
  const checker=path.resolve(root,'../tools/validate_embedded_releases.py');
  execFileSync(path.resolve(root,'../.venv',process.platform==='win32'?'Scripts/python.exe':'bin/python'),[checker,repository,...ids],{stdio:'inherit'});
 }
 // Emit only descriptors and archives, not loose source or private keys.
 const staged=path.join(work,'mini-apps');await mkdir(staged);
 const copied=new Set();
 for(const id of ids) {
  const manifest=await readFile(path.join(repository,id,'latest.json'));
  const release=JSON.parse(JSON.parse(manifest.toString()).payload);
  await mkdir(path.join(staged,id),{recursive:true});
  await copyFile(path.join(repository,id,'latest.json'),path.join(staged,id,'latest.json'));
  for(const bundle of [release.app,release.ui]) {
   const relative=`${bundle.id}/${bundle.version}/bundle.zip`;
   if(copied.has(relative))continue;
   await mkdir(path.dirname(path.join(staged,relative)),{recursive:true});
   await copyFile(path.join(repository,relative),path.join(staged,relative));copied.add(relative);
  }
 }
 await mkdir(output,{recursive:true});
 // This task owns only mini-apps beneath its generated output, never other host assets.
 const incoming=path.join(output,'.mini-apps-incoming');
 await rm(incoming,{recursive:true,force:true});
 const {cp}=await import('node:fs/promises');await cp(staged,incoming,{recursive:true});
 await rm(path.join(output,'mini-apps'),{recursive:true,force:true});
 await rename(incoming,path.join(output,'mini-apps'));
 console.log(`Embedded ${version}: ${ids.length} apps and their shared archives -> ${output}`);
} finally { await rm(work,{recursive:true,force:true}); }
