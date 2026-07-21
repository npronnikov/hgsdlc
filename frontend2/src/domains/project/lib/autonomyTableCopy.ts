/**
 * Tooltip-тексты и summary-builder'ы для таблицы Autonomy.
 * Порт дословный из frontend/src/utils/autonomyTableCopy.js.
 */

export const ACTUAL_GATES_TOOLTIP =
  'Average number of human input and approval gates per successful run in the selected period. The second line shows the change versus the previous period.';

export const WAIT_TIME_TOOLTIP =
  'Average wait time at human input and approval gates per successful run in the selected period. The second line shows the total accumulated wait time across the selected period.';

export function buildGateSummary(inputGates: string, approvalGates: string): string {
  return `Per run: ${inputGates} input, ${approvalGates} approvals`;
}

export function buildGateDeltaSummary(inputDelta: string, approvalDelta: string): string {
  return `Vs previous: ${inputDelta} input, ${approvalDelta} approvals`;
}

export function buildWaitSummary(inputWait: string, approvalWait: string): string {
  return `Per run: ${inputWait} input, ${approvalWait} approvals`;
}

export function buildWaitTotalSummary(inputWaitTotal: string, approvalWaitTotal: string): string {
  return `Total: ${inputWaitTotal} input, ${approvalWaitTotal} approvals`;
}
