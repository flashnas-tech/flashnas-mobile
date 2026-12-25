export type SpaceLabel = {spaceId:string;kind:string;name:string};
export type SpaceLocation = {spaceId:string;path:string};
/** Presentation only. Authorized roots and destination validation remain in the shared host. */
export function spacePathLabel(spaces:SpaceLabel[], target:SpaceLocation, personal:string, unknown:string):string {
 const space=spaces.find(s=>s.spaceId===target.spaceId);
 const name=space?.kind==='personal'?personal:space?.name||unknown;
 return target.path?(name==='/'?'/'+target.path.replace(/^\/+/, ''):`${name} / ${target.path}`):name;
}
