import path from 'node:path';

export function publishedAssetName(filename, outputRoot, selectedIds, paths = path) {
  const relative = paths.relative(paths.resolve(outputRoot), paths.resolve(filename)).split(paths.sep).join('/');
  if (relative.startsWith('../') || paths.isAbsolute(relative)) throw new Error('Mini-app output escapes build root');
  if (relative.startsWith('shared/') && relative.endsWith('.js')) return 'shared-ui/' + relative.slice(7);
  const id = paths.basename(relative, '.js');
  return relative === id + '.js' && selectedIds.includes(id) ? id + '/main.js' : null;
}

export function deliveryGraph(outputs, publishedName) {
  const graph = {};
  for (const [filename, metadata] of Object.entries(outputs)) {
    const name = publishedName(filename);
    if (!name) continue;
    if (Object.hasOwn(graph, name)) throw new Error('Duplicate Mini-app published chunk');
    graph[name] = [...new Set(metadata.imports.map(item => {
      const target = publishedName(item.path);
      if (item.external || !target) throw new Error('Mini-app has an unresolved/external chunk dependency');
      return target;
    }))];
  }
  for (const dependencies of Object.values(graph)) {
    if (dependencies.some(name => !Object.hasOwn(graph, name))) throw new Error('Mini-app dependency output is missing');
  }
  return graph;
}
