import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import {
  buildAutonomyDashboardSnapshot,
  calculateDelta,
  formatDeltaPercent,
} from './autonomyDashboard.js';

describe('autonomy dashboard calculations', () => {
  it('calculates deltas against the previous period snapshot', () => {
    assert.equal(calculateDelta(120, 100), 20);
    assert.equal(calculateDelta(80, 100), -20);
    assert.equal(calculateDelta(0, 0), 0);
  });

  it('formats delta percentage with explicit sign', () => {
    assert.equal(formatDeltaPercent(120, 100), '+20%');
    assert.equal(formatDeltaPercent(80, 100), '-20%');
    assert.equal(formatDeltaPercent(0, 0), '0%');
  });

  it('builds a project snapshot with weighted autonomy and per-flow metrics', () => {
    const snapshot = buildAutonomyDashboardSnapshot({
      key: '30d',
      label: '30 days',
      compareLabel: 'vs previous 30 days',
      project: {
        id: 'alpha',
        name: 'Alpha Program',
        flows: [
          {
            id: 'design-flow',
            name: 'Design Flow',
            nodes: 8,
            humanGates: 2,
            current: {
              successfulRuns: 30,
              failedRuns: 10,
              humanGateMinutes: 200,
              reworks: 4,
            },
            previous: {
              successfulRuns: 20,
              failedRuns: 10,
              humanGateMinutes: 180,
              reworks: 6,
            },
          },
          {
            id: 'release-flow',
            name: 'Release Flow',
            nodes: 5,
            humanGates: 1,
            current: {
              successfulRuns: 50,
              failedRuns: 0,
              humanGateMinutes: 100,
              reworks: 1,
            },
            previous: {
              successfulRuns: 20,
              failedRuns: 0,
              humanGateMinutes: 120,
              reworks: 3,
            },
          },
        ],
      },
    });

    assert.equal(snapshot.summary.projectName, 'Alpha Program');
    assert.equal(snapshot.summary.totalRuns, 90);
    assert.equal(snapshot.summary.previousTotalRuns, 50);
    assert.equal(snapshot.summary.flowCount, 2);
    assert.equal(snapshot.summary.weightedAutonomyScore, 78);
    assert.equal(snapshot.summary.previousWeightedAutonomyScore, 77);
    assert.equal(snapshot.summary.deltaWeightedAutonomyScore, 1);
    assert.equal(snapshot.summary.avgHumanGateMinutesPerRun, 3);
    assert.equal(snapshot.summary.previousAvgHumanGateMinutesPerRun, 6);
    assert.equal(snapshot.summary.humanGateMinutes, 300);
    assert.equal(snapshot.summary.previousHumanGateMinutes, 300);
    assert.equal(snapshot.summary.reworks, 5);
    assert.equal(snapshot.summary.previousReworks, 9);
    assert.equal(snapshot.summary.autonomousRunShare, 56);
    assert.equal(snapshot.summary.previousAutonomousRunShare, 40);

    assert.equal(snapshot.flows[0].id, 'release-flow');
    assert.equal(snapshot.flows[0].autonomyScore, 80);
    assert.equal(snapshot.flows[0].avgHumanGateMinutesPerRun, 2);
    assert.equal(snapshot.flows[0].deltaAvgHumanGateMinutesPerRun, -4);
    assert.equal(snapshot.flows[0].totalRuns, 50);
    assert.equal(snapshot.flows[0].deltaTotalRuns, 30);
    assert.equal(snapshot.flows[0].reworks, 1);
    assert.equal(snapshot.flows[0].deltaReworks, -2);

    assert.equal(snapshot.flows[1].id, 'design-flow');
    assert.equal(snapshot.flows[1].autonomyScore, 75);
    assert.equal(snapshot.flows[1].avgHumanGateMinutesPerRun, 5);
    assert.equal(snapshot.flows[1].deltaAvgHumanGateMinutesPerRun, -1);
    assert.equal(snapshot.flows[1].deltaReworks, -2);
  });
});
