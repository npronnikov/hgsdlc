import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import {
  buildProjectAutonomyPath,
  buildProjectAutonomyCompareLabel,
} from './projectAutonomy.js';

describe('project autonomy helpers', () => {
  it('builds a project-scoped autonomy route', () => {
    assert.equal(
      buildProjectAutonomyPath('7f6d7e4b-2aa8-4c60-8f4b-8f8e3d2a9c11'),
      '/projects/7f6d7e4b-2aa8-4c60-8f4b-8f8e3d2a9c11/autonomy',
    );
  });

  it('formats current and previous utc ranges for the autonomy header', () => {
    assert.equal(
      buildProjectAutonomyCompareLabel({
        current_from: '2026-05-17T00:00:00Z',
        current_to: '2026-06-16T00:00:00Z',
        previous_from: '2026-04-17T00:00:00Z',
        previous_to: '2026-05-17T00:00:00Z',
      }),
      '17 May 2026 - 16 Jun 2026 vs 17 Apr 2026 - 17 May 2026 (UTC)',
    );
  });
});
