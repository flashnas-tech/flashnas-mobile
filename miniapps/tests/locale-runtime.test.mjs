import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import {fileURLToPath} from 'node:url';
import vm from 'node:vm';
import {build} from 'esbuild';

const languages=JSON.parse(readFileSync(new URL('../../resources/locales.json',import.meta.url))).languages;
const bundled=await build({
 entryPoints:[fileURLToPath(new URL('../src/i18n.ts',import.meta.url))],
 bundle:true,write:false,format:'cjs',platform:'browser',
 plugins:[{name:'fixture-presentation',setup(builder){
  builder.onResolve({filter:/^\.\/host$/},()=>({path:'host',namespace:'fixture'}));
  builder.onLoad({filter:/.*/,namespace:'fixture'},()=>({
   contents:'export const host = async operation => globalThis.presentation(operation)'
  }));
 }}]
});

function load(context) {
 const sandbox={module:{exports:{}},document:{documentElement:{}},presentation(operation) {
  assert.equal(operation,'presentation');
  return context;
 }};
 vm.runInNewContext(bundled.outputFiles[0].text,sandbox);
 return {runtime:sandbox.module.exports,dom:sandbox.document.documentElement};
}

test('the shipped i18n module follows each native locale and formats named arguments',async()=>{
 const presentation={};
 const {runtime,dom}=load(presentation);
 assert.deepEqual(Object.keys(runtime.catalogs),languages.map(row=>row.miniApp));
 for(const {miniApp:locale} of languages) {
  const catalog=JSON.parse(readFileSync(new URL('../src/locales/'+locale+'.json',import.meta.url)));
  Object.assign(presentation,{locale,localServerName:true});
  await runtime.initializeLocale();
  assert.equal(runtime.locale,locale);
  assert.equal(dom.lang,locale);
  assert.equal(runtime.localServerName,true);
  for(const key of ['设置名称','登录与安全','尚未添加同步文件夹','目录示例','暂无摄像头','暂无任务']) {
   assert.ok(catalog[key]?.trim(),locale+' '+key);
   assert.equal(runtime.t(key),catalog[key],locale+' '+key);
  }
  const key='已处理 {count}';
  assert.equal(runtime.t(key,{count:1309}),catalog[key].replace('{count}','1309'));
  for(const prefix of ['此电脑暂不提供','暂无']) {
   const needsSpace=!['zh','zh-Hant','ja'].includes(locale);
   assert.equal(/\s$/u.test(runtime.t(prefix)),needsSpace,locale+' '+prefix);
  }
  assert.equal(runtime.number(1234.5),new Intl.NumberFormat(locale,{maximumFractionDigits:1}).format(1234.5));
 }
});

test('unknown, inherited and missing languages fall back to English without retaining a previous host policy',async()=>{
 const presentation={locale:'zh',localServerName:true};
 const {runtime,dom}=load(presentation);
 await runtime.initializeLocale();
 for (const locale of ['zz','constructor','__proto__',undefined]) {
  delete presentation.localServerName;
  presentation.locale=locale;
  await runtime.initializeLocale();
  assert.equal(runtime.locale,'en');
  assert.equal(dom.lang,'en');
  assert.equal(runtime.localServerName,false);
  assert.equal(runtime.t('暂无摄像头'),'No cameras');
 }
});
