import test from 'node:test';
import assert from 'node:assert/strict';

import { applyCatalogIdInput, applyCatalogScopeChange } from './catalogIdScope.js';

test('applyCatalogIdInput keeps team-scope ids unchanged', () => {
  assert.equal(applyCatalogIdInput('my-flow', 'team'), 'my-flow');
});

test('applyCatalogScopeChange does not rewrite existing id when switching scope', () => {
  assert.deepEqual(applyCatalogScopeChange('team', 'team-my-flow'), {
    scope: 'team',
    id: 'team-my-flow',
  });
  assert.deepEqual(applyCatalogScopeChange('organization', 'my-flow'), {
    scope: 'organization',
    id: 'my-flow',
  });
});
