import { describe, it, expect } from 'vitest';

import {
  buildOrganizationReplacementConfirmText,
  hasPublishedOrganizationConflict,
} from './catalogPublishGuard';

describe('catalogPublishGuard', () => {
  it('hasPublishedOrganizationConflict returns true only for published organization versions', () => {
    expect(hasPublishedOrganizationConflict([])).toBe(false);
    expect(
      hasPublishedOrganizationConflict([{ status: 'draft', scope: 'organization' }]),
    ).toBe(false);
    expect(hasPublishedOrganizationConflict([{ status: 'published', scope: 'team' }])).toBe(false);
    expect(
      hasPublishedOrganizationConflict([{ status: 'published', scope: 'organization' }]),
    ).toBe(true);
    expect(hasPublishedOrganizationConflict([{ status: 'published' }])).toBe(true);
  });

  it('buildOrganizationReplacementConfirmText mentions replacement risk and entity id', () => {
    const text = buildOrganizationReplacementConfirmText('flow', 'checkout-review');

    expect(text).toMatch(/organization/i);
    expect(text).toMatch(/team/i);
    expect(text).toMatch(/checkout-review/);
    expect(text).toMatch(/replace/i);
  });
});
