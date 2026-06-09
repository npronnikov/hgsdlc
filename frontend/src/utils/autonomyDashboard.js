export function calculateDelta(currentValue, previousValue) {
  return Number(currentValue || 0) - Number(previousValue || 0);
}

function clampScore(value) {
  return Math.max(0, Math.min(100, Math.round(value)));
}

function roundMetric(value) {
  return Math.round(Number(value || 0));
}

function sumRuns(snapshot) {
  return Number(snapshot?.successfulRuns || 0) + Number(snapshot?.failedRuns || 0);
}

function calculateAutonomyScore({ nodes, humanGates }) {
  if (nodes <= 0) {
    return 0;
  }
  return clampScore((1 - (Number(humanGates || 0) / Number(nodes || 0))) * 100);
}

function calculateAverageMinutesPerRun(totalMinutes, totalRuns) {
  if (totalRuns <= 0) {
    return 0;
  }
  return roundMetric(totalMinutes / totalRuns);
}

function calculateWeightedAverage(entries, selector, weightSelector) {
  const totals = entries.reduce((acc, entry) => {
    const weight = Number(weightSelector(entry) || 0);
    return {
      weight: acc.weight + weight,
      value: acc.value + Number(selector(entry) || 0) * weight,
    };
  }, { weight: 0, value: 0 });

  if (totals.weight <= 0) {
    return 0;
  }
  return roundMetric(totals.value / totals.weight);
}

export function formatDeltaPercent(currentValue, previousValue) {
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

function createFlowSnapshot(flow) {
  const current = flow?.current || {};
  const previous = flow?.previous || {};
  const totalRuns = sumRuns(current);
  const previousTotalRuns = sumRuns(previous);
  const humanGateMinutes = Number(current.humanGateMinutes || 0);
  const previousHumanGateMinutes = Number(previous.humanGateMinutes || 0);
  const reworks = Number(current.reworks || 0);
  const previousReworks = Number(previous.reworks || 0);
  const autonomyScore = calculateAutonomyScore(flow);
  const avgHumanGateMinutesPerRun = calculateAverageMinutesPerRun(humanGateMinutes, totalRuns);
  const previousAvgHumanGateMinutesPerRun = calculateAverageMinutesPerRun(previousHumanGateMinutes, previousTotalRuns);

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
    deltaAvgHumanGateMinutesPerRun: calculateDelta(avgHumanGateMinutesPerRun, previousAvgHumanGateMinutesPerRun),
    reworks,
    previousReworks,
    deltaReworks: calculateDelta(reworks, previousReworks),
    deltaReworksPct: formatDeltaPercent(reworks, previousReworks),
  };
}

export function buildAutonomyDashboardSnapshot(period) {
  const project = period?.project || {};
  const flows = Array.isArray(project.flows) ? project.flows.map(createFlowSnapshot) : [];

  const totalRuns = flows.reduce((sum, flow) => sum + flow.totalRuns, 0);
  const previousTotalRuns = flows.reduce((sum, flow) => sum + flow.previousTotalRuns, 0);
  const humanGateMinutes = flows.reduce((sum, flow) => sum + flow.humanGateMinutes, 0);
  const previousHumanGateMinutes = flows.reduce((sum, flow) => sum + flow.previousHumanGateMinutes, 0);
  const reworks = flows.reduce((sum, flow) => sum + flow.reworks, 0);
  const previousReworks = flows.reduce((sum, flow) => sum + flow.previousReworks, 0);

  const weightedAutonomyScore = calculateWeightedAverage(flows, (flow) => flow.autonomyScore, (flow) => flow.totalRuns);
  const previousWeightedAutonomyScore = calculateWeightedAverage(
    flows,
    (flow) => flow.autonomyScore,
    (flow) => flow.previousTotalRuns,
  );
  const avgHumanGatesPerRun = calculateWeightedAverage(flows, (flow) => flow.humanGates, (flow) => flow.totalRuns);
  const previousAvgHumanGatesPerRun = calculateWeightedAverage(
    flows,
    (flow) => flow.humanGates,
    (flow) => flow.previousTotalRuns,
  );
  const avgHumanGateMinutesPerRun = calculateAverageMinutesPerRun(humanGateMinutes, totalRuns);
  const previousAvgHumanGateMinutesPerRun = calculateAverageMinutesPerRun(previousHumanGateMinutes, previousTotalRuns);

  const autonomousRunShare = totalRuns > 0
    ? roundMetric((flows.reduce((sum, flow) => sum + (flow.autonomyScore >= 80 ? flow.totalRuns : 0), 0) / totalRuns) * 100)
    : 0;
  const previousAutonomousRunShare = previousTotalRuns > 0
    ? roundMetric((flows.reduce((sum, flow) => sum + (flow.autonomyScore >= 80 ? flow.previousTotalRuns : 0), 0) / previousTotalRuns) * 100)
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
      deltaWeightedAutonomyScore: calculateDelta(weightedAutonomyScore, previousWeightedAutonomyScore),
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
