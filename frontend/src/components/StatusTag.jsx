import { Tag } from 'antd';

const toneMap = {
  published: 'ok',
  active: 'ok',
  completed: 'ok',
  succeeded: 'ok',
  submitted: 'ok',
  approved: 'ok',
  produced: 'ok',
  healthy: 'ok',
  pending_approval: 'warn',
  queued: 'warn',
  waiting_gate: 'warn',
  human_takeover: 'warn',
  awaiting_input: 'warn',
  awaiting_decision: 'warn',
  takeover_in_progress: 'warn',
  rework_requested: 'warn',
  pending: 'warn',
  degraded: 'warn',
  mutation: 'warn',
  human_input: 'warn',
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

export function formatStatusLabel(value) {
  if (!value) {
    return 'Unknown';
  }
  if (value === 'queued') {
    return 'Queued - Waiting For Capacity';
  }
  return String(value)
    .replace(/_/g, ' ')
    .replace(/\s+/g, ' ')
    .trim()
    .replace(/\b\w/g, (match) => match.toUpperCase());
}

export default function StatusTag({ value, ...rest }) {
  const tone = toneMap[value] || 'neutral';
  return (
    <Tag className={`status-chip status-chip-${tone}`} {...rest}>
      {formatStatusLabel(value)}
    </Tag>
  );
}
