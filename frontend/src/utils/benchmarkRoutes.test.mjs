import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import {
  benchmarkLabPath,
  buildBenchmarkLabBreadcrumbLabels,
  parseBenchmarkLabLocation,
} from './benchmarkRoutes.js';

describe('benchmark lab routes', () => {
  it('uses the case id directly under benchmark', () => {
    assert.equal(
      benchmarkLabPath('d9551c22-ffd9-4070-8d62-2d4b9ec7072c'),
      '/benchmark/d9551c22-ffd9-4070-8d62-2d4b9ec7072c',
    );
  });

  it('recognizes the canonical case route', () => {
    assert.deepEqual(
      parseBenchmarkLabLocation('/benchmark/d9551c22-ffd9-4070-8d62-2d4b9ec7072c'),
      {
        isBenchmarkLabRoute: true,
        benchmarkCaseId: 'd9551c22-ffd9-4070-8d62-2d4b9ec7072c',
        isLegacyBenchmarkLabRoute: false,
        canonicalPath: '/benchmark/d9551c22-ffd9-4070-8d62-2d4b9ec7072c',
      },
    );
  });

  it('keeps legacy lab urls parseable with a canonical target', () => {
    assert.deepEqual(
      parseBenchmarkLabLocation('/benchmark/lab/d9551c22-ffd9-4070-8d62-2d4b9ec7072c'),
      {
        isBenchmarkLabRoute: true,
        benchmarkCaseId: 'd9551c22-ffd9-4070-8d62-2d4b9ec7072c',
        isLegacyBenchmarkLabRoute: true,
        canonicalPath: '/benchmark/d9551c22-ffd9-4070-8d62-2d4b9ec7072c',
      },
    );
  });

  it('labels benchmark lab breadcrumbs as a single section plus project', () => {
    assert.deepEqual(
      buildBenchmarkLabBreadcrumbLabels(
        { project_id: 'logos', name: 'Case Name', artifact_id: 'skill-a' },
        [{ id: 'logos', name: 'Logos' }],
      ),
      ['Benchmark Lab', 'Logos'],
    );
  });
});
