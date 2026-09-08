import { Typography } from 'antd';
import { useTranslation } from 'react-i18next';

interface Period { current_from?: string | null; current_to?: string | null; previous_from?: string | null; previous_to?: string | null }
export function AnalyticsPeriod({ period }: { period?: Period }) {
  const { t } = useTranslation();
  if (!period) return null;
  const date = (value: string | null | undefined, exclusiveEnd = false) => {
    if (!value) return '—';
    const parsed = new Date(value).getTime();
    return Number.isNaN(parsed) ? '—' : new Date(parsed - (exclusiveEnd ? 1 : 0)).toISOString().slice(0, 10);
  };
  return <Typography.Paragraph type="secondary" className="analytics-period">
    {t('analytics.periodComparison', { from: date(period.current_from), to: date(period.current_to, true),
      previousFrom: date(period.previous_from), previousTo: date(period.previous_to, true) })}
  </Typography.Paragraph>;
}
