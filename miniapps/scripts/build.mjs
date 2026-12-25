import {build} from 'esbuild';
import {compile} from 'svelte/compiler';
import {readFile,writeFile,mkdir,rm,readdir,copyFile} from 'node:fs/promises';
import {execFileSync} from 'node:child_process';
import path from 'node:path';
import {publishedAssetName,deliveryGraph} from './delivery-graph.mjs';
import {buildVersions} from './build-versions.mjs';
import {activeMiniApps} from './embedded-manifest.mjs';
const root=process.cwd(),out=path.resolve(process.env.MINI_OUTPUT||path.join(root,'dist'));
const versions=JSON.parse(await readFile(path.join(root,'embedded-version.json'),'utf8'));
const selected=process.env.MINI_APP_ID;
const {shared:version,app:appVersion}=buildVersions(versions,process.env);
const repositoryPython=path.resolve(root,'../.venv',process.platform==='win32'?'Scripts/python.exe':'bin/python');
const python=process.env.MINI_PYTHON||repositoryPython;
if(path.resolve(python)!==repositoryPython)throw Error('Mini-app packaging requires the mobile repository Python environment');
const catalog=JSON.parse(await readFile(path.join(root,"catalog.json"),"utf8"));
// CI delivery identity is included in the existing payload. Native consumers continue
// reading bridge/preview/app/ui; this does not introduce another descriptor format.
const buildMode=process.env.MINI_BUILD_MODE||'debug';
if(!['release','debug'].includes(buildMode))throw Error('Invalid mini-app build mode');
const delivery={productId:'flashnas',brandId:'flashnas',target:'any',buildMode};
if(process.env.MINI_DELIVERY_CONTEXT){
 const requested=JSON.parse(process.env.MINI_DELIVERY_CONTEXT);
 if(!requested || Object.keys(requested).length!==Object.keys(delivery).length ||
    Object.entries(delivery).some(([key,value])=>requested[key]!==value)) {
  throw Error('Mini-app delivery context must match FlashNAS and the selected build mode');
 }
}
const manifest=JSON.parse(await readFile(path.join(root,'delivery.json'),'utf8'));
const active=activeMiniApps(manifest,versions);
await mkdir(out,{recursive:true});
const entryNames={access:'Access',download:'Downloads',nvr:'Nvr',management:'Management',network:'Network',sync:'Sync'};
for(const entries of [entryNames,catalog]) {
 if(Object.keys(entries).length!==active.length||active.some(id=>!Object.hasOwn(entries,id)))throw Error('Mini-app entries and catalog must match delivery');
}
if(selected&&!active.includes(selected))throw Error('unknown mini-app');
const selectedIds=selected?[selected]:active;
// Never mix a previous catalog into a full build or delete someone else's output.
if(!selected) {
 for(const item of await readdir(out,{withFileTypes:true})) {
  if(active.includes(item.name)||(!item.isDirectory()&&!item.isSymbolicLink()))continue;
  if(item.isSymbolicLink()||(await readdir(path.join(out,item.name))).includes('latest.json')) {
   throw Error('Unexpected mini-app output '+item.name+'; choose a clean MINI_OUTPUT directory');
  }
 }
}
await rm(path.join(out,'public-key.txt'),{force:true});
await mkdir('.build',{recursive:true});
for(const [id,name] of Object.entries(entryNames)){
 const optional=id==='nvr'||id==='download';
 const inline=id==='sync'||id==='access';
 const gate=optional?`import Gate from '../src/DownloadPreparationPage.svelte';`:
  inline?"import Panel from '../src/InlinePreparation.svelte';":"";
 const mountPage=optional?`mount(Gate,{target,props:{moduleId:${JSON.stringify(id)},page:App,presentation}})`:
  inline?'mount(App,{target,props:{preparationUi:{Panel,presentation}}})':'mount(App,{target})';
 await writeFile(`.build/${id}.js`,`import {mount} from 'svelte';import App from '../src/${name}.svelte';${gate}import {initializeLocale} from '../src/i18n';const target=document.getElementById('app');initializeLocale().then((presentation)=>${mountPage});`);
}
const result=await build({entryPoints:active.map(id=>`.build/${id}.js`),bundle:true,splitting:true,format:'esm',target:'es2020',minify:true,write:false,metafile:true,outdir:'.build/output',chunkNames:'shared/[name]-[hash]',plugins:[{name:'svelte',setup(build){build.onLoad({filter:/\.svelte$/},async({path:filename})=>{const source=await readFile(filename,'utf8');const result=compile(source,{filename,generate:'client',css:'injected',dev:false});for(const w of result.warnings)console.warn(filename,w.code,w.message);return {contents:result.js.code,loader:'ts',resolveDir:path.dirname(filename)}})}}]});
const uiDir=path.join(out,'shared-ui',version,'files');await rm(uiDir,{recursive:true,force:true});await mkdir(uiDir,{recursive:true});
const appDirs={};for(const id of selectedIds){appDirs[id]=path.join(out,id,appVersion(id),'files');await rm(appDirs[id],{recursive:true,force:true});await mkdir(appDirs[id],{recursive:true})}
for(const file of result.outputFiles){const relative=path.relative(path.resolve('.build/output'),file.path).split(path.sep).join('/');if(relative.startsWith('shared/'))await writeFile(path.join(uiDir,relative.slice(7)),file.contents);else if(appDirs[path.basename(relative,'.js')])await writeFile(path.join(appDirs[path.basename(relative,'.js')],'main.js'),file.contents)}
// Keep the compiler's static chunk dependency graph inside the descriptor.
const publishedName=filename=>publishedAssetName(filename,'.build/output',selectedIds);
const assetGraph=deliveryGraph(result.metafile.outputs,publishedName);
await copyFile('src/theme.css',path.join(uiDir,'theme.css'));await mkdir(path.join(uiDir,'icons'),{recursive:true});
await copyFile('../resources/icons/Material-LICENSE.txt',path.join(uiDir,'Material-LICENSE.txt'));
const iconRoot=path.resolve('../resources/icons/android');
for(const name of ['upload','search','photos','doc','phone','mine','list','computer','close','plus','chevron','folder','info','refresh','remoteAccess','remoteDownload','camera','visibility','visibilityOff','relay','check','pause','play','more','trash','settings','record','restore','offline','muted','download','video'])await copyFile(path.join(iconRoot,name+'.svg'),path.join(uiDir,'icons',name+'.svg'));
async function descriptor(id,dir,bundleVersion=version){
 const zip=path.resolve(dir,'../bundle.zip');
 await rm(zip,{force:true});
 const files=JSON.parse(execFileSync(python,['-B',path.join(root,'scripts/archive.py'),dir,zip],{cwd:root,encoding:'utf8'}));
 files.sort((a,b)=>a.path.localeCompare(b.path));
 return {id,version:bundleVersion,files};
}
const shared=await descriptor('shared-ui',uiDir);
for(const [id,dir] of Object.entries(appDirs)){await writeFile(path.join(dir,'index.html'),`<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><link rel="stylesheet" href="/shared/theme.css"><title>${id}</title></head><body><div id="app"></div><script type="module" src="/main.js"></script></body></html>`);await copyFile(`src/${id}.preview.json`,path.join(dir,'preview.json'));const app=await descriptor(id,dir,appVersion(id));const payload=JSON.stringify({catalog:catalog[id],bridge:1,preview:!((id==='management' && process.env.MINI_MANAGEMENT_PREVIEW!=='1') || (id==='nvr' && process.env.MINI_NVR_PREVIEW!=='1') || id==='access' || id==='download' || id==='network' || id==='sync'),app,ui:shared,assetGraph:Object.fromEntries(Object.entries(assetGraph).filter(([name])=>name.startsWith(id+'/')||name.startsWith('shared-ui/'))),delivery});await writeFile(path.join(out,id,'latest.json'),JSON.stringify({payload}));console.log(id,app.files.reduce((n,f)=>n+f.size,0),'bytes + shared',shared.files.reduce((n,f)=>n+f.size,0))}
await rm('.build',{recursive:true,force:true});
