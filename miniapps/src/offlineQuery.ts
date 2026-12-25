import {rpc} from './host';

export async function offlineQuery(method:string) {
 const result=await rpc(method,{offlineSnapshot:1});
 // Hosts predating registered queries return the live RPC payload.
 return result?.source==='saved'||result?.source==='missing'||result?.source==='live'
  ? result : {source:'live',value:result};
}
