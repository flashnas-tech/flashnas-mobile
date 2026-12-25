// Byte-for-byte snapshot of the NVR catalog. Update as a unit, never as a second allowlist.
import catalog from './go2rtc-camera-compatibility.json';
export type CameraEntry = {id:string;providerId:string;names:Record<string,string>;model?:string;aliases?:string[];discoveryModels?:string[];supportLevel?:string;setupMethod:string;addable:boolean};
export const providers = catalog.providers;
export const entries:CameraEntry[] = [
 ...providers.filter(p=>p.addable).map(p=>({...p,id:`provider:${p.id}`,providerId:p.id})),
 ...catalog.models.filter(m=>m.addable && ['supported','limited'].includes(m.supportLevel))
];
export function cameraName(entry:CameraEntry,language:string) {return entry.names[language==='zh'?'zh-CN':'en-US'] || entry.model || entry.id}
export function cameraSearch(query:string) {
 const needle=query.trim().toLocaleLowerCase();
 return entries.filter(entry=>{
  const provider=providers.find(p=>p.id===entry.providerId)!;
  return [entry.id,entry.model,...Object.values(entry.names),...Object.values(provider.names),...(entry.aliases||[]),...(entry.discoveryModels||[])].join(' ').toLocaleLowerCase().includes(needle);
 });
}
export function cameraSetup(entry:CameraEntry) {
 const provider=providers.find(p=>p.id===entry.providerId)!;
 return {...provider,setupMethod:entry.setupMethod,canonicalProviderId:('canonicalProviderId' in provider ? provider.canonicalProviderId : provider.id) as string};
}
export function extraCameraFields(provider:string) {
 const fields:Record<string,string[]>={wyze:['apiId','apiKey'],roborock:['pin'],ring:['code'],nest:['clientId','clientSecret','refreshToken','projectId'],homekit:['pin']};
 return fields[provider]||[];
}
