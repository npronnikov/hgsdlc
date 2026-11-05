/**
 * Персистентная раскрываемая сводка диагностик API (контракт —
 * docs/architecture/api-errors.md, «Frontend integration contract»).
 *
 * Гарантии:
 *   - показывает ПОЛНЫЕ тексты всех полученных диагностик (без необратимого
 *     усечения): длинная причина читается целиком, перенос по словам;
 *   - при явном усечении бэкендом (details.violations_truncated) добавляет
 *     поясняющую строку;
 *   - неизвестный path остаётся здесь, а не отбрасывается;
 *   - ничего неdismiss-ится сам: живёт, пока живёт ошибка вызывающей формы.
 */

import { useState, type CSSProperties } from 'react';
import { Alert, Button } from 'antd';
import { useTranslation } from 'react-i18next';

import { errorTexts } from '@shared/lib/errorText';

export interface ErrorSummaryProps {
  /** Ошибка транспорта (ApiRequestError и совместимые) или что угодно строковое. */
  error: unknown;
  /** Заголовок операции («Не удалось сохранить…»); для набора — с счётчиком. */
  fallback?: string;
  /** Сколько строк видно до раскрытия. */
  maxVisible?: number;
  className?: string;
  style?: CSSProperties;
}

const LIST_STYLE: CSSProperties = {
  margin: 0,
  paddingLeft: '1.2em',
  whiteSpace: 'pre-wrap',
  overflowWrap: 'anywhere',
};

export function ErrorSummary({ error, fallback, maxVisible = 5, className, style }: ErrorSummaryProps): JSX.Element | null {
  const { t } = useTranslation();
  const [expanded, setExpanded] = useState(false);

  const { lines, truncated } = errorTexts(error);
  if (lines.length === 0) {
    return null;
  }
  const all = truncated ? [...lines, t('errors.truncatedNote')] : lines;
  const collapsible = all.length > maxVisible;
  const shown = collapsible && !expanded ? all.slice(0, maxVisible) : all;
  const heading = fallback
    ? (all.length > 1 ? `${fallback} (${all.length})` : fallback)
    : (all.length > 1 ? t('errors.summaryTitle', { count: all.length }) : t('common.error'));

  return (
    <Alert
      type="error"
      showIcon
      role="alert"
      className={className}
      style={style}
      message={heading}
      description={
        <div>
          <ul style={LIST_STYLE}>
            {shown.map((line, index) => (
              // строки бэкенда могут повторяться — ключ по индексу набора
              <li key={`${index}:${line.slice(0, 32)}`}>{line}</li>
            ))}
          </ul>
          {collapsible && (
            <Button type="link" size="small" style={{ padding: 0 }} onClick={() => setExpanded((v) => !v)}>
              {expanded ? t('errors.showLess') : t('errors.showMore', { count: all.length })}
            </Button>
          )}
        </div>
      }
    />
  );
}
