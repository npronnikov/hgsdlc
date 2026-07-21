import { describe, it, expect } from 'vitest';

import {
  benchmarkLabPath,
  buildBenchmarkLabBreadcrumbLabels,
  parseBenchmarkLabLocation,
} from './benchmarkRoutes';

describe('benchmark lab routes', () => {
  it('uses the case id directly under benchmark', () => {
    expect(benchmarkLabPath('d9551c22-ffd9-4070-8d62-2d4b9ec7072c')).toBe(
      '/benchmark/d9551c22-ffd9-4070-8d62-2d4b9ec7072c',
    );
  });

  it('recognizes the canonical case route', () => {
    expect(
      parseBenchmarkLabLocation('/benchmark/d9551c22-ffd9-4070-8d62-2d4b9ec7072c'),
    ).toEqual({
      isBenchmarkLabRoute: true,
      benchmarkCaseId: 'd9551c22-ffd9-4070-8d62-2d4b9ec7072c',
      isLegacyBenchmarkLabRoute: false,
      canonicalPath: '/benchmark/d9551c22-ffd9-4070-8d62-2d4b9ec7072c',
    });
  });

  it('keeps legacy lab urls parseable with a canonical target', () => {
    expect(
      parseBenchmarkLabLocation('/benchmark/lab/d9551c22-ffd9-4070-8d62-2d4b9ec7072c'),
    ).toEqual({
      isBenchmarkLabRoute: true,
      benchmarkCaseId: 'd9551c22-ffd9-4070-8d62-2d4b9ec7072c',
      isLegacyBenchmarkLabRoute: true,
      canonicalPath: '/benchmark/d9551c22-ffd9-4070-8d62-2d4b9ec7072c',
    });
  });

  it('labels benchmark lab breadcrumbs as a single section plus project', () => {
    expect(
      buildBenchmarkLabBreadcrumbLabels(
        { project_id: 'logos', name: 'Case Name', artifact_id: 'skill-a' },
        [{ id: 'logos', name: 'Logos' }],
      ),
    ).toEqual(['Benchmark Lab', 'Logos']);
  });
});
