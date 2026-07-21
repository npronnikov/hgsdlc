import { describe, it, expect } from 'vitest';

import { formatRunConsoleUserRequest } from './runConsoleUserRequest';

describe('run console user request formatting', () => {
  it('returns N/A for blank values', () => {
    expect(formatRunConsoleUserRequest('   ')).toBe('N/A');
  });

  it('returns the full request when it fits the limit', () => {
    expect(formatRunConsoleUserRequest('Short request')).toBe('Short request');
  });

  it('truncates long requests to 150 characters and appends ellipsis', () => {
    const longRequest = 'a'.repeat(151);
    expect(formatRunConsoleUserRequest(longRequest)).toBe(`${'a'.repeat(150)}...`);
  });
});
