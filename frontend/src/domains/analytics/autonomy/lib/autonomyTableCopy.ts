/**
 * Tooltip-тексты и summary-builder'ы для таблицы Autonomy.
 * Порт дословный из frontend/src/utils/autonomyTableCopy.js.
 */

import type { TFunction } from 'i18next';

export const ACTUAL_GATES_TOOLTIP =
  'Average number of human input and approval gates per successful run in the selected period. The second line shows the change versus the previous period.';

export const WAIT_TIME_TOOLTIP =
  'Average wait time at human input and approval gates per successful run in the selected period. The second line shows the total accumulated wait time across the selected period.';

export function buildGateSummary(inputGates: string, approvalGates: string, t?: TFunction): string {
  return (
    t?.('autonomy.gateSummaryPerRun', { input: inputGates, approvals: approvalGates }) ??
    `Per run: ${inputGates} input, ${approvalGates} approvals`
  );
}

export function buildGateDeltaSummary(
  inputDelta: string,
  approvalDelta: string,
  t?: TFunction,
): string {
  return (
    t?.('autonomy.gateDeltaVsPrevious', { input: inputDelta, approvals: approvalDelta }) ??
    `Vs previous: ${inputDelta} input, ${approvalDelta} approvals`
  );
}

export function buildWaitSummary(inputWait: string, approvalWait: string, t?: TFunction): string {
  return (
    t?.('autonomy.waitSummaryPerRun', { input: inputWait, approvals: approvalWait }) ??
    `Per run: ${inputWait} input, ${approvalWait} approvals`
  );
}

export function buildWaitTotalSummary(
  inputWaitTotal: string,
  approvalWaitTotal: string,
  t?: TFunction,
): string {
  return (
    t?.('autonomy.waitTotalSummary', { input: inputWaitTotal, approvals: approvalWaitTotal }) ??
    `Total: ${inputWaitTotal} input, ${approvalWaitTotal} approvals`
  );
}
