import { expect, it } from 'vitest';
import { mergeRunProjection } from './runEventProjection';
import type { RunProjection } from './runEventFeed';

it('marks compact requests and invalidates the URL when the PR changes', () => {
  const snapshot = { runId: 'r', resourceVersion: 3, featureRequestPreview: 'x'.repeat(200),
    repositories: [{ alias: 'service', prNumber: 17, resourceVersion: 3 }], repositoriesComplete: true } as RunProjection;
  const preview = mergeRunProjection(null, snapshot);
  expect(preview).toMatchObject({ feature_request_preview: true });
  expect(mergeRunProjection(preview, { ...snapshot, featureRequestPreview: 'latest' })).toMatchObject({
    feature_request_preview: true, feature_request: 'latest',
  });
  const hydrated = mergeRunProjection({ run_id: 'r', feature_request: 'x'.repeat(500),
    repositories: [{ alias: 'service', pr_number: 14, pr_url: '/pull/14' }] }, snapshot);
  expect(hydrated.feature_request).toHaveLength(500);
  expect(hydrated).toMatchObject({ feature_request_preview: false });
  expect(hydrated.repositories[0]?.pr_url).toBeUndefined();
  const newer = { run_id: 'r', repositories: [{ alias: 'service', pr_number: 19, pr_url: '/pull/19', resource_version: 4 }] };
  expect(mergeRunProjection(newer, snapshot).repositories).toEqual(newer.repositories);
});

it('drops prior snapshot permissions on retry and cleanup', () => {
  const prior = { run_id: 'r', status: 'failed', failure_snapshot_available: true };
  const projection = { runId: 'r', resourceVersion: 4, status: 'QUEUED', repositories: [] } as unknown as RunProjection;
  expect(mergeRunProjection(prior, projection).failure_snapshot_available).toBeUndefined();
  expect(mergeRunProjection(prior, { ...projection, status: 'FAILED', clearedAt: '2026-01-01' })
    .failure_snapshot_available).toBeUndefined();
});
