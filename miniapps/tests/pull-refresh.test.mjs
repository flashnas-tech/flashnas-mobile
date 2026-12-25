import test from 'node:test';
import assert from 'node:assert/strict';
import {readFileSync} from 'node:fs';
import ts from 'typescript';

// Exercise the actual action with touch events; no browser, RPC or product state is replaced.
function harness({top=0,sheet=false,enabled=true}={}) {
 class Node extends EventTarget {
  scrollTop=top;hidden=true;children=[];isConnected=true;
  closest(selector){return selector==='.sheet'&&sheet?this:null;}
  setAttribute(){} prepend(child){this.children.unshift(child);} remove(){this.isConnected=false;}
 }
 const node=new Node(),document={createElement:()=>new Node(),scrollingElement:node};
 const source=ts.transpileModule(readFileSync('src/pullRefresh.ts','utf8'),{
  compilerOptions:{module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2020}
 }).outputText;
 const exports={};new Function('exports','require','document',source)(exports,()=>({t:key=>key}),document);
 let calls=0,release;
 const action=exports.pullRefresh(node,{enabled:()=>enabled,refresh:()=>{calls++;return new Promise(resolve=>release=resolve);}});
 function touch(type,x,y){const event=new Event(type,{cancelable:true});event.touches=type==='touchend'?[]:[{clientX:x,clientY:y}];node.dispatchEvent(event);return event;}
 const drag=(x=0,y=80)=>{touch('touchstart',0,0);touch('touchmove',x,y);touch('touchend',x,y);};
 return {node,action,touch,drag,calls:()=>calls,release:()=>release?.(),enable:value=>enabled=value};
}

test('PAGE-02: one refresh for a completed pull, busy gestures do not duplicate it',async()=>{
 const h=harness();h.drag();await Promise.resolve();assert.equal(h.calls(),1);
 h.drag();await Promise.resolve();assert.equal(h.calls(),1);
 h.release();await new Promise(resolve=>setImmediate(resolve));
 h.drag();await Promise.resolve();assert.equal(h.calls(),2);h.release();h.action.destroy();
});
test('PAGE-02: short/horizontal/upward/cancelled gestures never refresh',async()=>{
 const h=harness();h.drag(0,20);h.drag(90,100);h.drag(0,-80);
 h.touch('touchstart',0,0);h.touch('touchmove',0,90);h.touch('touchcancel',0,90);h.touch('touchend',0,90);
 await Promise.resolve();assert.equal(h.calls(),0);h.action.destroy();
});
test('PAGE-06: only the top of the owning sheet can refresh',async()=>{
 const h=harness({top:40,sheet:true});h.drag();await Promise.resolve();assert.equal(h.calls(),0);
 h.node.scrollTop=0;h.drag();await Promise.resolve();assert.equal(h.calls(),1);h.release();h.action.destroy();
});
test('PAGE-07: disabled or disposed surfaces do not issue late refreshes',async()=>{
 const h=harness({enabled:false});h.drag();await Promise.resolve();assert.equal(h.calls(),0);
 h.enable(true);h.drag();h.action.destroy();await Promise.resolve();assert.equal(h.calls(),0);
 h.drag();await Promise.resolve();assert.equal(h.calls(),0);
});
