/**
 * WorkBar — прогресс эксперимента (макет §4.4 workHtml): сегмент = кандидат,
 * квадрат = задача; закрашено = завершено, пульс-квадрат = выполняется;
 * M×K ≥ 100 → сплошные линии с пульс-краем; серая дорожка если терминален.
 * Стили — bench.css (импортируется страницами; переиспользование на странице
 * эксперимента — держать корень под .bench-page).
 */

import { Tooltip } from 'antd';
import { useTranslation } from 'react-i18next';
import { MERGE_THRESHOLD, candColor, candGlyph } from '../../model/constants';
import type { SuiteShape, SuiteStatus } from '../../model/types';

const TERMINAL: ReadonlySet<string> = new Set(['completed', 'failed', 'cancelled']);

export interface WorkBarProps {
  status: SuiteStatus;
  shape: SuiteShape;
  /** выполнено задач по кандидату (длина = K). */
  byCand: readonly number[];
  doneCount: number;
  /** Реестр прячет счётчик «N/N запусков» — итог виден по скорам чипов. */
  showCounter?: boolean;
  /** Страница эксперимента: клик по квадрату = дровер клетки. */
  onSquareClick?: (ordinal: number, taskIndex: number) => void;
  squareTitle?: (ordinal: number, taskIndex: number) => string;
}

export function WorkBar({
  status,
  shape,
  byCand,
  doneCount,
  showCounter = true,
  onSquareClick,
  squareTitle,
}: WorkBarProps): JSX.Element {
  const { t } = useTranslation();
  const term = TERMINAL.has(status);
  const live = !term;
  const M = shape.tasks;
  const k = shape.variants;
  const merged = M * k >= MERGE_THRESHOLD;

  return (
    <div>
      <div className="workbar">
        {byCand.map((n, i) => {
          const glyph = candGlyph(i);
          const color = candColor(i);
          const track = term ? '#eef0f3' : `${color}2e`;
          const segTitle = t('bench.common.workbarSegHint', { glyph, done: n, total: M });
          if (merged) {
            return (
              <Tooltip key={i} title={segTitle}>
                <div className="seg prop">
                  <div
                    className="pf"
                    style={{ width: `${Math.round((n / M) * 1000) / 10}%`, background: color }}
                  />
                  {live && n < M && <div className="pf-edge" style={{ background: `${color}91` }} />}
                  <div className="pf-track" style={{ background: track }} />
                </div>
              </Tooltip>
            );
          }
          return (
            <Tooltip key={i} title={segTitle}>
              <div className="seg">
                {Array.from({ length: M }, (_, j) => {
                  const isEdge = live && j === n;
                  const bg = j < n ? color : isEdge ? `${color}91` : track;
                  const clickable = Boolean(onSquareClick);
                  return (
                    <div
                      key={j}
                      className={`sq${isEdge ? ' live' : ''}`}
                      style={{ background: bg, ...(clickable ? { cursor: 'pointer' } : null) }}
                      role={clickable ? 'button' : undefined}
                      tabIndex={clickable ? 0 : undefined}
                      aria-label={clickable && squareTitle ? squareTitle(i, j) : undefined}
                      onClick={clickable ? () => onSquareClick?.(i, j) : undefined}
                      onKeyDown={
                        clickable
                          ? (event) => {
                              if (event.key === 'Enter' || event.key === ' ') {
                                event.preventDefault();
                                onSquareClick?.(i, j);
                              }
                            }
                          : undefined
                      }
                    />
                  );
                })}
              </div>
            </Tooltip>
          );
        })}
      </div>
      {showCounter && (
        <div className="worknums">
          {doneCount}/{M * k} {t('bench.plural.runs', { count: M * k })}
          {status === 'failed' && doneCount < M * k && (
            <>
              {' '}
              <span className="brk">{t('bench.suite.brk')}</span>
            </>
          )}
        </div>
      )}
    </div>
  );
}
