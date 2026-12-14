import { Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { i18n } from '@shared/i18n';

/**
 * Перенос frontend/src/components/StatusTag.jsx: status-чип с тон-картой
 * (ok/warn/err/info/neutral). Чистый UI — без сети. 22 потребителя v1.
 * formatStatusLabel — чистая функция, экспортируется отдельно.
 */

type Tone = 'ok' | 'warn' | 'err' | 'info' | 'neutral';

const toneMap: Record<string, Tone> = {
  published: 'ok',
  active: 'ok',
  completed: 'ok',
  succeeded: 'ok',
  submitted: 'ok',
  approved: 'ok',
  produced: 'ok',
  healthy: 'ok',
  pending_approval: 'warn',
  waiting_gate: 'warn',
  human_takeover: 'warn',
  awaiting_input: 'warn',
  awaiting_merge: 'warn',
  awaiting_assignee_decision: 'warn',
  review_in_progress: 'warn',
  awaiting_final_assignee_decision: 'warn',
  waiting_external_gate: 'warn',
  stopping: 'warn',
  takeover_in_progress: 'warn',
  rework_requested: 'warn',
  pending: 'warn',
  degraded: 'warn',
  mutation: 'warn',
  human_input: 'warn',
  ai_clarification: 'warn',
  publish_failed: 'err',
  crashed: 'err',
  failed: 'err',
  rejected: 'err',
  failed_validation: 'err',
  blocked: 'err',
  publishing: 'info',
  waiting_publish: 'info',
  created: 'info',
  running: 'info',
  queued: 'info',
  branch: 'info',
  local: 'info',
  pr: 'info',
  AI: 'info',
  agent: 'info',
  human_approval: 'info',
  runtime: 'info',
  human: 'info',
  draft: 'neutral',
  archived: 'neutral',
  cancelled: 'neutral',
  skipped: 'neutral',
  system: 'neutral',
};

export function formatStatusLabel(value: string | null | undefined): string {
  if (!value) {
    return i18n.t('common.unknown');
  }
  if (value === 'stopping') {
    return i18n.t('runConsole.stopping');
  }
  if (value === 'local') {
    return i18n.t('publishMode.noPublication');
  }
  if (value === 'ai_clarification') {
    return i18n.t('clarification.title');
  }
  return String(value)
    .replace(/_/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
    .replace(/\b\w/g, (match) => match.toUpperCase());
}

export interface StatusTagProps {
  value: string | null | undefined;
  [key: string]: unknown;
}

export function StatusTag({ value, ...rest }: StatusTagProps): JSX.Element {
  const { t } = useTranslation();
  const tone: Tone = (value != null && toneMap[value]) || 'neutral';
  return (
    <Tag className={`status-chip status-chip-${tone}`} {...rest}>
      {value ? formatStatusLabel(value) : t('common.unknown')}
    </Tag>
  );
}
