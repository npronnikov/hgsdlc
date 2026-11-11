import { Tag } from 'antd';
import { useTranslation } from 'react-i18next';

const colors: Record<string, string> = {
  PASS: 'green', FAIL: 'red',
  COMPLETED: 'green', EVALUATED: 'green', VALID: 'green', HEALTHY: 'green', AUTOMATIC: 'green',
  RUNNING: 'blue', PREPARING: 'blue', PENDING: 'default', DRAFT: 'default', OTHER_FLOW: 'blue',
  SELF_FLOW: 'purple', MANUAL: 'purple', ASSISTANCE_REQUIRED: 'orange',
  FAILED: 'red', CANCELLED: 'red', EVALUATION_FAILED: 'red', EVIDENCE_FAILED: 'red', INVALID: 'red',
};

export function BenchmarkLabel({ value }: { value: string | null | undefined }): JSX.Element {
  const { t } = useTranslation();
  return <>{value ? t(`benchRebuild.badge.${value}`, { defaultValue: value }) : '—'}</>;
}

export function BenchmarkBadge({ value }: { value: string | null | undefined }): JSX.Element {
  return <Tag color={colors[value || ''] || 'default'}><BenchmarkLabel value={value} /></Tag>;
}
