/** This client ships only default apps. The version table must match them exactly. */
export function activeMiniApps(delivery, versions) {
 const spec=delivery?.miniApps;
 const ids=spec?.ids;
 const apps=versions?.apps;
 if(!Array.isArray(ids)||!ids.length||spec.sharedId!=='shared-ui'||
    Object.keys(spec).some(key=>key!=='ids'&&key!=='sharedId')||
    !apps||new Set(ids).size!==ids.length||Object.keys(apps).length!==ids.length||
    ids.some(id=>typeof id!=='string'||!/^([a-z][a-z0-9-]{0,31})$/.test(id)||id===spec.sharedId||!Object.hasOwn(apps,id))) {
  throw Error('Invalid default mini-app delivery manifest');
 }
 return [...ids];
}
