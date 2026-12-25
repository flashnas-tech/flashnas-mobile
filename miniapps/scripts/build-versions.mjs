// One shared-UI identity across independent delivery and host-embedded builds.
export function buildVersions(config, env) {
 const selected=env.MINI_APP_ID;
 const shared=selected ? config.version : (env.MINI_VERSION || config.version);
 const app=id => (env.MINI_VERSION && (!selected || selected===id)) ? env.MINI_VERSION : config.apps[id].version;
 const valid=value=>/^(0|[1-9]\d*)\.[0-9]\.[0-9]$/.test(value);
 if(!valid(shared)||Object.keys(config.apps).some(id=>!valid(app(id)))) throw Error('Mini-app version must be X.Y.Z; Y and Z must be single digits');
 return {shared,app};
}
