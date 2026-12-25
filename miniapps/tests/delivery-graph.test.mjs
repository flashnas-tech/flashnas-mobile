import test from 'node:test';
import assert from 'node:assert/strict';
import path from 'node:path';
import {publishedAssetName, deliveryGraph} from '../scripts/delivery-graph.mjs';

test('Windows output paths retain the shared-ui directory', () => {
  const root = 'C:\\build\\output';
  assert.equal(publishedAssetName(root + '\\shared\\chunk.js', root, ['access'], path.win32), 'shared-ui/chunk.js');
  assert.equal(publishedAssetName(root + '\\access.js', root, ['access'], path.win32), 'access/main.js');
  assert.equal(publishedAssetName(root + '\\other.js', root, ['access'], path.win32), null);
  assert.throws(() => publishedAssetName('C:\\outside.js', root, ['access'], path.win32));
});

test('signed graph contains only selected app and complete shared chunk closure', () => {
  const names = {'out/access.js': 'access/main.js', 'out/shared/a.js': 'shared-ui/a.js', 'out/shared/b.js': 'shared-ui/b.js'};
  const outputs = {
    'out/access.js': {imports: [{path: 'out/shared/a.js'}]},
    'out/shared/a.js': {imports: [{path: 'out/shared/b.js'}, {path: 'out/shared/b.js'}]},
    'out/shared/b.js': {imports: []},
    'out/other.js': {imports: []},
  };
  assert.deepEqual(deliveryGraph(outputs, name => names[name]), {
    'access/main.js': ['shared-ui/a.js'], 'shared-ui/a.js': ['shared-ui/b.js'], 'shared-ui/b.js': [],
  });
  delete outputs['out/shared/b.js'];
  assert.throws(() => deliveryGraph(outputs, name => names[name]), /missing/);
  outputs['out/shared/b.js'] = {imports: []};
  outputs['out/access.js'].imports[0].external = true;
  assert.throws(() => deliveryGraph(outputs, name => names[name]), /external/);
});
