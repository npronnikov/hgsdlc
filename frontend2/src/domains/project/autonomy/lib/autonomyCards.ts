/**
 * Строит массив summary-карточек из AutonomySnapshot.
 * Порт дословный useMemo-block `summaryCards` из pages/Autonomy.jsx.
 */

import type { AutonomySnapshot } from '../model';
import {
  deltaTone,
  formatDecimal,
  formatInteger,
  formatMinutes,
  signedValue,
  type AutonomyTone,
} from './autonomyFormat';

export interface SummaryCard {
  key: string;
  title: string;
  value: string;
  delta: string;
  tone: AutonomyTone;
  context: string;
  tooltip: string;
}

export function buildSummaryCards(data: AutonomySnapshot | null): SummaryCard[] {
  const summary = data?.summary;
  if (!summary) {
    return [];
  }
  const flows = data?.flows;
  return [
    {
      key: 'weighted-autonomy',
      title: 'Weighted autonomy index',
      value: `${summary.weighted_structural_autonomy_index_pct}%`,
      delta: `${signedValue(summary.delta_weighted_structural_autonomy_index_pp, ' pp')} vs previous period`,
      tone: deltaTone(summary.delta_weighted_structural_autonomy_index_pp),
      context: `${formatInteger(flows?.length || 0)} flows in union view`,
      tooltip: 'Weighted structural autonomy index across the project flow union. Higher value means a larger share of the flow structure can complete without human gates. Delta shows change in percentage points versus the previous period.',
    },
    {
      key: 'input-gates-per-run',
      title: 'Avg input gates per run',
      value: formatDecimal(summary.avg_input_gate_instances_per_successful_run),
      delta: `${signedValue(summary.delta_avg_input_gate_instances_per_successful_run)} vs previous period`,
      tone: deltaTone(summary.delta_avg_input_gate_instances_per_successful_run, true),
      context: `${formatInteger(summary.successful_runs_current)} successful runs`,
      tooltip: 'Average number of human input gate instances per successful run in the selected period. Lower is better. Delta shows how much this average changed versus the previous period.',
    },
    {
      key: 'approval-gates-per-run',
      title: 'Avg approval gates per run',
      value: formatDecimal(summary.avg_approval_gate_instances_per_successful_run),
      delta: `${signedValue(summary.delta_avg_approval_gate_instances_per_successful_run)} vs previous period`,
      tone: deltaTone(summary.delta_avg_approval_gate_instances_per_successful_run, true),
      context: `${formatInteger(summary.successful_runs_previous)} previous successful runs`,
      tooltip: 'Average number of human approval gate instances per successful run in the selected period. Lower is better. Delta shows how much this average changed versus the previous period.',
    },
    {
      key: 'input-wait',
      title: 'Avg input wait per run',
      value: formatMinutes(summary.avg_input_gate_wait_minutes_per_successful_run),
      delta: `${signedValue(summary.delta_avg_input_gate_wait_minutes_per_successful_run, ' min')} vs previous period`,
      tone: deltaTone(summary.delta_avg_input_gate_wait_minutes_per_successful_run, true),
      context: `${formatMinutes(summary.input_gate_wait_minutes_total)} total in period`,
      tooltip: 'Average time successful runs spent waiting at human input gates. Lower is better. Total shows the full accumulated wait time across the selected period. Delta compares the average per run against the previous period.',
    },
    {
      key: 'approval-wait',
      title: 'Avg approval wait per run',
      value: formatMinutes(summary.avg_approval_gate_wait_minutes_per_successful_run),
      delta: `${signedValue(summary.delta_avg_approval_gate_wait_minutes_per_successful_run, ' min')} vs previous period`,
      tone: deltaTone(summary.delta_avg_approval_gate_wait_minutes_per_successful_run, true),
      context: `${formatMinutes(summary.approval_gate_wait_minutes_total)} total in period`,
      tooltip: 'Average time successful runs spent waiting at human approval gates. Lower is better. Total shows the full accumulated wait time across the selected period. Delta compares the average per run against the previous period.',
    },
    {
      key: 'reworks',
      title: 'Reworks',
      value: formatInteger(summary.rework_requested_count),
      delta: `${signedValue(summary.delta_rework_requested_count)} vs previous period`,
      tone: deltaTone(summary.delta_rework_requested_count, true),
      context: 'Count of REWORK_REQUESTED gate events',
      tooltip: 'Total number of rework requests raised by gates in the selected period. Higher value means more runs were sent back for additional work. Delta compares the count with the previous period.',
    },
    {
      key: 'successful-runs',
      title: 'Successful runs',
      value: formatInteger(summary.successful_runs_current),
      delta: `${signedValue(summary.delta_successful_runs)} vs previous period`,
      tone: deltaTone(summary.delta_successful_runs),
      context: `Previous ${formatInteger(summary.successful_runs_previous)}`,
      tooltip: 'Number of successful production runs included in the selected period. This is the base volume used by the per-run averages. Delta compares current successful run count with the previous period.',
    },
    {
      key: 'bypassed-runs',
      title: 'Runs with gates bypassed',
      value: formatInteger(summary.successful_runs_with_gates_bypassed_current),
      delta: `${signedValue(summary.delta_successful_runs_with_gates_bypassed)} vs previous period`,
      tone: deltaTone(summary.delta_successful_runs_with_gates_bypassed, true),
      context: `Previous ${formatInteger(summary.successful_runs_with_gates_bypassed_previous)}`,
      tooltip: 'Number of successful runs where at least one gate was bypassed. This highlights diagnostic or policy exceptions rather than normal autonomous execution. Delta compares the count with the previous period.',
    },
  ];
}
