import { describe, it, expect } from 'vitest';

import {
  buildAutonomyDashboardSnapshot,
  calculateDelta,
  formatDeltaPercent,
} from './autonomyDashboard';

describe('autonomy dashboard calculations', () => {
  it('calculates deltas against the previous period snapshot', () => {
    expect(calculateDelta(120, 100)).toBe(20);
    expect(calculateDelta(80, 100)).toBe(-20);
    expect(calculateDelta(0, 0)).toBe(0);
  });

  it('formats delta percentage with explicit sign', () => {
    expect(formatDeltaPercent(120, 100)).toBe('+20%');
    expect(formatDeltaPercent(80, 100)).toBe('-20%');
    expect(formatDeltaPercent(0, 0)).toBe('0%');
  });

  it('builds a project snapshot with weighted autonomy and per-flow metrics', () => {
    // v1 присылал в snapshot также humanGateMinutes/reworks — v2-typing строго типизирует
    // FlowSnapshotInput только под successful/failed runs, но рантайм-код читает extra-поля
    // через индекс-доступ (см. autonomyDashboard.ts:132-137), поэтому кастуем расширение типа.
    const periodSnapshot = {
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
    };
    const snapshot = buildAutonomyDashboardSnapshot(
      periodSnapshot as unknown as Parameters<typeof buildAutonomyDashboardSnapshot>[0],
    );

    expect(snapshot.summary.projectName).toBe('Alpha Program');
    expect(snapshot.summary.totalRuns).toBe(90);
    expect(snapshot.summary.previousTotalRuns).toBe(50);
    expect(snapshot.summary.flowCount).toBe(2);
    expect(snapshot.summary.weightedAutonomyScore).toBe(78);
    expect(snapshot.summary.previousWeightedAutonomyScore).toBe(77);
    expect(snapshot.summary.deltaWeightedAutonomyScore).toBe(1);
    expect(snapshot.summary.avgHumanGateMinutesPerRun).toBe(3);
    expect(snapshot.summary.previousAvgHumanGateMinutesPerRun).toBe(6);
    expect(snapshot.summary.humanGateMinutes).toBe(300);
    expect(snapshot.summary.previousHumanGateMinutes).toBe(300);
    expect(snapshot.summary.reworks).toBe(5);
    expect(snapshot.summary.previousReworks).toBe(9);
    expect(snapshot.summary.autonomousRunShare).toBe(56);
    expect(snapshot.summary.previousAutonomousRunShare).toBe(40);

    expect(snapshot.flows[0]?.id).toBe('release-flow');
    expect(snapshot.flows[0]?.autonomyScore).toBe(80);
    expect(snapshot.flows[0]?.avgHumanGateMinutesPerRun).toBe(2);
    expect(snapshot.flows[0]?.deltaAvgHumanGateMinutesPerRun).toBe(-4);
    expect(snapshot.flows[0]?.totalRuns).toBe(50);
    expect(snapshot.flows[0]?.deltaTotalRuns).toBe(30);
    expect(snapshot.flows[0]?.reworks).toBe(1);
    expect(snapshot.flows[0]?.deltaReworks).toBe(-2);

    expect(snapshot.flows[1]?.id).toBe('design-flow');
    expect(snapshot.flows[1]?.autonomyScore).toBe(75);
    expect(snapshot.flows[1]?.avgHumanGateMinutesPerRun).toBe(5);
    expect(snapshot.flows[1]?.deltaAvgHumanGateMinutesPerRun).toBe(-1);
    expect(snapshot.flows[1]?.deltaReworks).toBe(-2);
  });
});
