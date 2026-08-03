import { describe, it, expect } from 'vitest';

import {
  buildProjectAutonomyCompareLabel,
  buildProjectAutonomyPath,
} from './projectAutonomy';

describe('project autonomy helpers', () => {
  it('builds a project-scoped autonomy route', () => {
    expect(buildProjectAutonomyPath('7f6d7e4b-2aa8-4c60-8f4b-8f8e3d2a9c11')).toBe(
      '/projects/7f6d7e4b-2aa8-4c60-8f4b-8f8e3d2a9c11/autonomy',
    );
  });

  it('formats current and previous utc ranges for the autonomy header', () => {
    expect(
      buildProjectAutonomyCompareLabel({
        current_from: '2026-05-17T00:00:00Z',
        current_to: '2026-06-16T00:00:00Z',
        previous_from: '2026-04-17T00:00:00Z',
        previous_to: '2026-05-17T00:00:00Z',
      }),
    ).toBe('17 May 2026 - 16 Jun 2026 vs 17 Apr 2026 - 17 May 2026 (UTC)');
  });
});
