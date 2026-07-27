import { describe, it, expect } from 'vitest';

import { applyCatalogIdInput, applyCatalogScopeChange } from './catalogIdScope';

describe('catalog id/scope passthroughs', () => {
  // Примечание: в v1 применялась сигнатура applyCatalogIdInput(value, scope).
  // В v2 scope убран (он identity-passthrough), но лишний аргумент не меняет поведения.
  it('applyCatalogIdInput keeps team-scope ids unchanged', () => {
    expect(applyCatalogIdInput('my-flow')).toBe('my-flow');
  });

  it('applyCatalogScopeChange does not rewrite existing id when switching scope', () => {
    expect(applyCatalogScopeChange('team', 'team-my-flow')).toEqual({
      scope: 'team',
      id: 'team-my-flow',
    });
    expect(applyCatalogScopeChange('organization', 'my-flow')).toEqual({
      scope: 'organization',
      id: 'my-flow',
    });
  });
});
