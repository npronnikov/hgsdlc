import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import { formatRunConsoleUserRequest } from './runConsoleUserRequest.js';

describe('run console user request formatting', () => {
  it('returns N/A for blank values', () => {
    assert.equal(formatRunConsoleUserRequest('   '), 'N/A');
  });

  it('returns the full request when it fits the limit', () => {
    assert.equal(
      formatRunConsoleUserRequest('Short request'),
      'Short request',
    );
  });

  it('truncates long requests to 150 characters and appends ellipsis', () => {
    const longRequest = 'a'.repeat(151);
    assert.equal(
      formatRunConsoleUserRequest(longRequest),
      `${'a'.repeat(150)}...`,
    );
  });
});
