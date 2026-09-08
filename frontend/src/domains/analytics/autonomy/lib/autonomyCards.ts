/**
 * Строит массив summary-карточек из AutonomySnapshot.
 * Порт дословный useMemo-block `summaryCards` из pages/Autonomy.jsx.
 */

import type { TFunction } from 'i18next';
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

export function buildSummaryCards(data: AutonomySnapshot | null, t: TFunction): SummaryCard[] {
  const summary = data?.summary;
  if (!summary) {
    return [];
  }
  const flows = data?.flows;
  return [
    {
      key: 'weighted-autonomy',
      title: t('autonomy.cardWeightedAutonomyIndex'),
      value: `${summary.weighted_structural_autonomy_index_pct}%`,
      delta: t('autonomy.deltaVsPrevious', { value: signedValue(summary.delta_weighted_structural_autonomy_index_pp, ' pp') }),
      tone: deltaTone(summary.delta_weighted_structural_autonomy_index_pp),
      context: t('autonomy.contextFlowsUnion', { count: Number(formatInteger(flows?.length || 0)) || 0 }),
      tooltip: t('autonomy.tooltipWeightedAutonomy'),
    },
    {
      key: 'input-gates-per-run',
      title: t('autonomy.cardAvgInputGates'),
      value: formatDecimal(summary.avg_input_gate_instances_per_successful_run),
      delta: t('autonomy.deltaVsPrevious', { value: signedValue(summary.delta_avg_input_gate_instances_per_successful_run) }),
      tone: deltaTone(summary.delta_avg_input_gate_instances_per_successful_run, true),
      context: t('autonomy.contextSuccessfulRuns', { count: Number(formatInteger(summary.successful_runs_current)) || 0 }),
      tooltip: t('autonomy.tooltipAvgInputGates'),
    },
    {
      key: 'approval-gates-per-run',
      title: t('autonomy.cardAvgApprovalGates'),
      value: formatDecimal(summary.avg_approval_gate_instances_per_successful_run),
      delta: t('autonomy.deltaVsPrevious', { value: signedValue(summary.delta_avg_approval_gate_instances_per_successful_run) }),
      tone: deltaTone(summary.delta_avg_approval_gate_instances_per_successful_run, true),
      context: t('autonomy.contextPreviousSuccessfulRuns', { count: Number(formatInteger(summary.successful_runs_previous)) || 0 }),
      tooltip: t('autonomy.tooltipAvgApprovalGates'),
    },
    {
      key: 'input-wait',
      title: t('autonomy.cardAvgInputWait'),
      value: formatMinutes(summary.avg_input_gate_wait_minutes_per_successful_run),
      delta: t('autonomy.deltaVsPrevious', { value: signedValue(summary.delta_avg_input_gate_wait_minutes_per_successful_run, ' min') }),
      tone: deltaTone(summary.delta_avg_input_gate_wait_minutes_per_successful_run, true),
      context: t('autonomy.contextTotalPeriod', { value: formatMinutes(summary.input_gate_wait_minutes_total) }),
      tooltip: t('autonomy.tooltipAvgInputWait'),
    },
    {
      key: 'approval-wait',
      title: t('autonomy.cardAvgApprovalWait'),
      value: formatMinutes(summary.avg_approval_gate_wait_minutes_per_successful_run),
      delta: t('autonomy.deltaVsPrevious', { value: signedValue(summary.delta_avg_approval_gate_wait_minutes_per_successful_run, ' min') }),
      tone: deltaTone(summary.delta_avg_approval_gate_wait_minutes_per_successful_run, true),
      context: t('autonomy.contextTotalPeriod', { value: formatMinutes(summary.approval_gate_wait_minutes_total) }),
      tooltip: t('autonomy.tooltipAvgApprovalWait'),
    },
    {
      key: 'reworks',
      title: t('autonomy.cardReworks'),
      value: formatInteger(summary.rework_requested_count),
      delta: t('autonomy.deltaVsPrevious', { value: signedValue(summary.delta_rework_requested_count) }),
      tone: deltaTone(summary.delta_rework_requested_count, true),
      context: t('autonomy.contextReworkEvents'),
      tooltip: t('autonomy.tooltipReworks'),
    },
    {
      key: 'successful-runs',
      title: t('autonomy.cardSuccessfulRuns'),
      value: formatInteger(summary.successful_runs_current),
      delta: t('autonomy.deltaVsPrevious', { value: signedValue(summary.delta_successful_runs) }),
      tone: deltaTone(summary.delta_successful_runs),
      context: t('autonomy.contextPreviousCount', { count: Number(formatInteger(summary.successful_runs_previous)) || 0 }),
      tooltip: t('autonomy.tooltipSuccessfulRuns'),
    },
    {
      key: 'bypassed-runs',
      title: t('autonomy.cardRunsGatesBypassed'),
      value: formatInteger(summary.successful_runs_with_gates_bypassed_current),
      delta: t('autonomy.deltaVsPrevious', { value: signedValue(summary.delta_successful_runs_with_gates_bypassed) }),
      tone: deltaTone(summary.delta_successful_runs_with_gates_bypassed, true),
      context: t('autonomy.contextPreviousCount', { count: Number(formatInteger(summary.successful_runs_with_gates_bypassed_previous)) || 0 }),
      tooltip: t('autonomy.tooltipRunsGatesBypassed'),
    },
  ];
}
