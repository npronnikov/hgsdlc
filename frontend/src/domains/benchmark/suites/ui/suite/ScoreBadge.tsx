/**
 * Балл 0–5 цветным текстом «4.8 / 5» (лестница ≥4.8/≥4/≥3, null → «нет
 * данных»); lg — крупный вариант дровера.
 */

import { useTranslation } from 'react-i18next';
import { fmtScore, scoreBadgeClass } from '../../model/derived';

export interface ScoreBadgeProps {
  score: number | null;
  lg?: boolean;
}

export function ScoreBadge({ score, lg }: ScoreBadgeProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <span
      className={`score ${scoreBadgeClass(score)}${lg ? ' lg' : ''}`}
      title={t('bench.cell.scoreTitle')}
    >
      {score == null ? t('bench.cell.scoreUnknown') : fmtScore(score)}
      {score != null && <span className="of5">{t('bench.suite.scoreOutOf5')}</span>}
    </span>
  );
}
