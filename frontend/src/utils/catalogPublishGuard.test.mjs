import test from 'node:test';
import assert from 'node:assert/strict';

import {
  buildOrganizationReplacementConfirmText,
  hasPublishedOrganizationConflict,
} from './catalogPublishGuard.js';

test('hasPublishedOrganizationConflict returns true only for published organization versions', () => {
  assert.equal(hasPublishedOrganizationConflict([]), false);
  assert.equal(hasPublishedOrganizationConflict([{ status: 'draft', scope: 'organization' }]), false);
  assert.equal(hasPublishedOrganizationConflict([{ status: 'published', scope: 'team' }]), false);
  assert.equal(hasPublishedOrganizationConflict([{ status: 'published', scope: 'organization' }]), true);
  assert.equal(hasPublishedOrganizationConflict([{ status: 'published' }]), true);
});

test('buildOrganizationReplacementConfirmText mentions replacement risk and entity id', () => {
  const text = buildOrganizationReplacementConfirmText('flow', 'checkout-review');

  assert.match(text, /organization/i);
  assert.match(text, /team/i);
  assert.match(text, /checkout-review/);
  assert.match(text, /replace/i);
});
