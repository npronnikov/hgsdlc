/**
 * Pure normalizers for the gate chat model/session selectors. Extracted from
 * GateChat so the global assistant toolbar shares ONE implementation and the
 * option labels/titles cannot drift between the two surfaces. No React/network.
 */
import type { ChatModelOption, ChatSessionOption } from './types';

export interface SelectOption {
  value: string;
  label: string;
  title: string;
}

/**
 * Normalize backend model options (chat/models) into antd Select options.
 * If the currently-selected value is missing from the list (race: current_*
 * arrives before the list), it is prepended so the Select always shows a label.
 */
export function normalizeModelOptions(
  options: ChatModelOption[] | undefined,
  currentValue?: string,
): SelectOption[] {
  const normalized = (Array.isArray(options) ? options : [])
    .map((option) => {
      const value = option?.model_id || option?.modelId || option?.value || '';
      if (!value) return null;
      return {
        value,
        label: option?.name || option?.label || value,
        title: option?.description || option?.name || value,
      };
    })
    .filter((o): o is SelectOption => o !== null);
  return currentValue && !normalized.some((o) => o.value === currentValue)
    ? [{ value: currentValue, label: currentValue, title: currentValue }, ...normalized]
    : normalized;
}

/** Normalize backend session options (chat/models) into antd Select options. */
export function normalizeSessionOptions(
  options: ChatSessionOption[] | undefined,
  currentValue?: string,
): SelectOption[] {
  const normalized = (Array.isArray(options) ? options : [])
    .map((option) => {
      const value = option?.session_id || option?.sessionId || option?.value || '';
      if (!value) return null;
      return {
        value,
        label:
          option?.label ||
          `${option?.node_id || option?.nodeId || 'ai'} · attempt ${option?.attempt_no || option?.attemptNo || 1}`,
        title: value,
      };
    })
    .filter((o): o is SelectOption => o !== null);
  return currentValue && !normalized.some((o) => o.value === currentValue)
    ? [{ value: currentValue, label: currentValue, title: currentValue }, ...normalized]
    : normalized;
}
