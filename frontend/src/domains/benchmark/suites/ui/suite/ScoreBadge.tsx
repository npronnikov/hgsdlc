/**
 * Бейдж балла 0–5 (макет §5.1 scoreBadge): лестница ≥4.8/≥4/≥3, null → «нет данных»;
 * lg — крупный вариант дровера; ring — «кольцо победы» цвета кандидата (§4.2).
 */

import { useTranslation } from 'react-i18next';
import { fmtScore, scoreBadgeClass } from '../../model/derived';

export interface ScoreBadgeProps {
  score: number | null;
  lg?: boolean;
  /** цвет кандидата для кольца победы строки. */
  ringColor?: string | null;
}

export function ScoreBadge({ score, lg, ringColor }: ScoreBadgeProps): JSX.Element {
  const { t } = useTranslation();
  const badge = (
    <span
      className={`score ${scoreBadgeClass(score)}${lg ? ' lg' : ''}`}
      title={t('bench.cell.scoreTitle')}
    >
      {score == null ? t('bench.cell.scoreUnknown') : fmtScore(score)}
    </span>
  );
  if (score == null || !ringColor) return badge;
  return (
    <span className="win-ring" style={{ boxShadow: `0 0 0 2px ${ringColor}` }}>
      {badge}
    </span>
  );
}
