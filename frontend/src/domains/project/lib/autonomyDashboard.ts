/**
 * Агрегатор snapshot'autonomy dashboard. Порт дословный из
 * frontend/src/utils/autonomyDashboard.js.
 *
 * ВАЖНО: используется pages/Autonomy.jsx (НЕ мёртвый код). Здесь — pure функции
 * над данными period/flow для построения snapshot-агрегатов по flow и project.
 */

export function calculateDelta(currentValue: number, previousValue: number): number {
  return Number(currentValue || 0) - Number(previousValue || 0);
}

function clampScore(value: number): number {
  return Math.max(0, Math.min(100, Math.round(value)));
}

function roundMetric(value: number): number {
  return Math.round(Number(value || 0));
}

interface FlowSnapshotInput {
  successfulRuns?: number;
  failedRuns?: number;
}

function sumRuns(snapshot: FlowSnapshotInput | null | undefined): number {
  return Number(snapshot?.successfulRuns || 0) + Number(snapshot?.failedRuns || 0);
}

interface AutonomyScoreInput {
  nodes?: number;
  humanGates?: number;
}

function calculateAutonomyScore({ nodes, humanGates }: AutonomyScoreInput): number {
  if ((nodes ?? 0) <= 0) {
    return 0;
  }
  return clampScore((1 - Number(humanGates || 0) / Number(nodes || 0)) * 100);
}

function calculateAverageMinutesPerRun(totalMinutes: number, totalRuns: number): number {
  if (totalRuns <= 0) {
    return 0;
  }
  return roundMetric(totalMinutes / totalRuns);
}

interface WeightedEntry {
  totalRuns?: number;
  previousTotalRuns?: number;
}

function calculateWeightedAverage<T extends WeightedEntry>(
  entries: T[],
  selector: (entry: T) => number,
  weightSelector: (entry: T) => number,
): number {
  const totals = entries.reduce(
    (acc, entry) => {
      const weight = Number(weightSelector(entry) || 0);
      return {
        weight: acc.weight + weight,
        value: acc.value + Number(selector(entry) || 0) * weight,
      };
    },
    { weight: 0, value: 0 },
  );

  if (totals.weight <= 0) {
    return 0;
  }
  return roundMetric(totals.value / totals.weight);
}

export function formatDeltaPercent(currentValue: number, previousValue: number): string {
  const current = Number(currentValue || 0);
  const previous = Number(previousValue || 0);
  if (previous === 0) {
    if (current === 0) {
      return '0%';
    }
    return '+100%';
  }
  const value = Math.round(((current - previous) / previous) * 100);
  if (value === 0) {
    return '0%';
  }
  return `${value > 0 ? '+' : ''}${value}%`;
}

export interface FlowInput {
  id: string;
  name: string;
  nodes?: number;
  humanGates?: number;
  current?: FlowSnapshotInput | null;
  previous?: FlowSnapshotInput | null;
}

export interface FlowSnapshot {
  id: string;
  name: string;
  nodes: number;
  humanGates: number;
  autonomyScore: number;
  totalRuns: number;
  previousTotalRuns: number;
  deltaTotalRuns: number;
  deltaTotalRunsPct: string;
  humanGateMinutes: number;
  previousHumanGateMinutes: number;
  deltaHumanGateMinutes: number;
  deltaHumanGateMinutesPct: string;
  avgHumanGateMinutesPerRun: number;
  previousAvgHumanGateMinutesPerRun: number;
  deltaAvgHumanGateMinutesPerRun: number;
  reworks: number;
  previousReworks: number;
  deltaReworks: number;
  deltaReworksPct: string;
  totalRunsAsWeight: number;
  previousTotalRunsAsWeight: number;
  autonomyScoreValue: number;
}

function createFlowSnapshot(flow: FlowInput): FlowSnapshot {
  const current = flow?.current || {};
  const previous = flow?.previous || {};
  const totalRuns = sumRuns(current);
  const previousTotalRuns = sumRuns(previous);
  const humanGateMinutes = Number((current as { humanGateMinutes?: number }).humanGateMinutes || 0);
  const previousHumanGateMinutes = Number(
    (previous as { humanGateMinutes?: number }).humanGateMinutes || 0,
  );
  const reworks = Number((current as { reworks?: number }).reworks || 0);
  const previousReworks = Number((previous as { reworks?: number }).reworks || 0);
  const autonomyScore = calculateAutonomyScore(flow);
  const avgHumanGateMinutesPerRun = calculateAverageMinutesPerRun(humanGateMinutes, totalRuns);
  const previousAvgHumanGateMinutesPerRun = calculateAverageMinutesPerRun(
    previousHumanGateMinutes,
    previousTotalRuns,
  );

  return {
    id: flow.id,
    name: flow.name,
    nodes: Number(flow.nodes || 0),
    humanGates: Number(flow.humanGates || 0),
    autonomyScore,
    totalRuns,
    previousTotalRuns,
    deltaTotalRuns: calculateDelta(totalRuns, previousTotalRuns),
    deltaTotalRunsPct: formatDeltaPercent(totalRuns, previousTotalRuns),
    humanGateMinutes,
    previousHumanGateMinutes,
    deltaHumanGateMinutes: calculateDelta(humanGateMinutes, previousHumanGateMinutes),
    deltaHumanGateMinutesPct: formatDeltaPercent(humanGateMinutes, previousHumanGateMinutes),
    avgHumanGateMinutesPerRun,
    previousAvgHumanGateMinutesPerRun,
    deltaAvgHumanGateMinutesPerRun: calculateDelta(
      avgHumanGateMinutesPerRun,
      previousAvgHumanGateMinutesPerRun,
    ),
    reworks,
    previousReworks,
    deltaReworks: calculateDelta(reworks, previousReworks),
    deltaReworksPct: formatDeltaPercent(reworks, previousReworks),
    totalRunsAsWeight: totalRuns,
    previousTotalRunsAsWeight: previousTotalRuns,
    autonomyScoreValue: autonomyScore,
  };
}

export interface AutonomyPeriodInput {
  key?: string;
  label?: string;
  compareLabel?: string;
  project?: {
    id?: string;
    name?: string;
    flows?: FlowInput[];
  } | null;
}

export interface AutonomyDashboardSnapshot {
  periodKey: string;
  periodLabel: string;
  compareLabel: string;
  summary: {
    projectId: string;
    projectName: string;
    flowCount: number;
    totalRuns: number;
    previousTotalRuns: number;
    humanGateMinutes: number;
    previousHumanGateMinutes: number;
    reworks: number;
    previousReworks: number;
    weightedAutonomyScore: number;
    previousWeightedAutonomyScore: number;
    deltaWeightedAutonomyScore: number;
    avgHumanGatesPerRun: number;
    previousAvgHumanGatesPerRun: number;
    deltaAvgHumanGatesPerRun: number;
    avgHumanGateMinutesPerRun: number;
    previousAvgHumanGateMinutesPerRun: number;
    deltaAvgHumanGateMinutesPerRun: number;
    autonomousRunShare: number;
    previousAutonomousRunShare: number;
    deltaAutonomousRunShare: number;
    deltaTotalRuns: number;
    deltaTotalRunsPct: string;
    deltaHumanGateMinutes: number;
    deltaHumanGateMinutesPct: string;
    deltaReworks: number;
    deltaReworksPct: string;
  };
  flows: FlowSnapshot[];
}

export function buildAutonomyDashboardSnapshot(
  period: AutonomyPeriodInput | null | undefined,
): AutonomyDashboardSnapshot {
  const project = period?.project || {};
  const flows = Array.isArray(project.flows)
    ? project.flows.map(createFlowSnapshot)
    : [];

  const totalRuns = flows.reduce((sum, flow) => sum + flow.totalRuns, 0);
  const previousTotalRuns = flows.reduce((sum, flow) => sum + flow.previousTotalRuns, 0);
  const humanGateMinutes = flows.reduce((sum, flow) => sum + flow.humanGateMinutes, 0);
  const previousHumanGateMinutes = flows.reduce(
    (sum, flow) => sum + flow.previousHumanGateMinutes,
    0,
  );
  const reworks = flows.reduce((sum, flow) => sum + flow.reworks, 0);
  const previousReworks = flows.reduce((sum, flow) => sum + flow.previousReworks, 0);

  const weightedAutonomyScore = calculateWeightedAverage(
    flows,
    (flow) => flow.autonomyScore,
    (flow) => flow.totalRuns,
  );
  const previousWeightedAutonomyScore = calculateWeightedAverage(
    flows,
    (flow) => flow.autonomyScore,
    (flow) => flow.previousTotalRuns,
  );
  const avgHumanGatesPerRun = calculateWeightedAverage(
    flows,
    (flow) => flow.humanGates,
    (flow) => flow.totalRuns,
  );
  const previousAvgHumanGatesPerRun = calculateWeightedAverage(
    flows,
    (flow) => flow.humanGates,
    (flow) => flow.previousTotalRuns,
  );
  const avgHumanGateMinutesPerRun = calculateAverageMinutesPerRun(humanGateMinutes, totalRuns);
  const previousAvgHumanGateMinutesPerRun = calculateAverageMinutesPerRun(
    previousHumanGateMinutes,
    previousTotalRuns,
  );

  const autonomousRunShare =
    totalRuns > 0
      ? roundMetric(
          (flows.reduce(
            (sum, flow) => sum + (flow.autonomyScore >= 80 ? flow.totalRuns : 0),
            0,
          ) /
            totalRuns) *
            100,
        )
      : 0;
  const previousAutonomousRunShare =
    previousTotalRuns > 0
      ? roundMetric(
          (flows.reduce(
            (sum, flow) => sum + (flow.autonomyScore >= 80 ? flow.previousTotalRuns : 0),
            0,
          ) /
            previousTotalRuns) *
            100,
        )
      : 0;

  const rankedFlows = [...flows].sort((left, right) => {
    if (right.autonomyScore !== left.autonomyScore) {
      return right.autonomyScore - left.autonomyScore;
    }
    return right.totalRuns - left.totalRuns;
  });

  return {
    periodKey: period?.key || '',
    periodLabel: period?.label || '',
    compareLabel: period?.compareLabel || '',
    summary: {
      projectId: project.id || '',
      projectName: project.name || 'Project',
      flowCount: flows.length,
      totalRuns,
      previousTotalRuns,
      humanGateMinutes,
      previousHumanGateMinutes,
      reworks,
      previousReworks,
      weightedAutonomyScore,
      previousWeightedAutonomyScore,
      deltaWeightedAutonomyScore: calculateDelta(
        weightedAutonomyScore,
        previousWeightedAutonomyScore,
      ),
      avgHumanGatesPerRun,
      previousAvgHumanGatesPerRun,
      deltaAvgHumanGatesPerRun: calculateDelta(avgHumanGatesPerRun, previousAvgHumanGatesPerRun),
      avgHumanGateMinutesPerRun,
      previousAvgHumanGateMinutesPerRun,
      deltaAvgHumanGateMinutesPerRun: calculateDelta(
        avgHumanGateMinutesPerRun,
        previousAvgHumanGateMinutesPerRun,
      ),
      autonomousRunShare,
      previousAutonomousRunShare,
      deltaAutonomousRunShare: calculateDelta(autonomousRunShare, previousAutonomousRunShare),
      deltaTotalRuns: calculateDelta(totalRuns, previousTotalRuns),
      deltaTotalRunsPct: formatDeltaPercent(totalRuns, previousTotalRuns),
      deltaHumanGateMinutes: calculateDelta(humanGateMinutes, previousHumanGateMinutes),
      deltaHumanGateMinutesPct: formatDeltaPercent(humanGateMinutes, previousHumanGateMinutes),
      deltaReworks: calculateDelta(reworks, previousReworks),
      deltaReworksPct: formatDeltaPercent(reworks, previousReworks),
    },
    flows: rankedFlows,
  };
}
