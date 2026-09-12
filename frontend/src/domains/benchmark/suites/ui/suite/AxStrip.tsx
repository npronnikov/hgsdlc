/**
 * AxStrip — лента квадратиков судьи (макет §7.5 axstrip): закрашено = оценено
 * (цвет по баллу), полая = нет данных, ⊘ = судья сбойнул, янтарный = человек,
 * янтарный контур = ждёт человека, livem = судья пишет вердикт. В дровере
 * квадрат кликабелен → таб «Судья» с прокруткой к строке метрики (flash).
 */

import { useTranslation } from 'react-i18next';
import { Tooltip } from 'antd';
import { scoreColor } from '../../model/derived';
import type { CellStatus, JudgeOutRecord } from '../../model/types';

export interface AxStripProps {
  judgeOut: readonly JudgeOutRecord[];
  status: CellStatus;
  judgeFailed: boolean;
  /** дровер: клик по квадрату — переход к строке метрики. */
  onSquareClick?: (record: JudgeOutRecord) => void;
}

export function AxStrip({ judgeOut, status, judgeFailed, onSquareClick }: AxStripProps): JSX.Element | null {
  const { t } = useTranslation();
  const evaluating = status === 'evaluating';

  if (evaluating && judgeOut.length === 0) {
    return (
      <Tooltip title={t('bench.cell.ax.writing')} placement="top">
        <span className="axstrip">
          {[0, 1, 2].map((i) => (
            <span key={i} className="axm livem" />
          ))}
        </span>
      </Tooltip>
    );
  }
  if (judgeOut.length === 0) return null;

  // агрегатный тултип ленты не нужен: у каждого квадрата свой тултип, а два
  // вложенных Tooltip (лента + квадрат) наслаивались друг на друга
  return (
    <span className="axstrip">
      {judgeOut.map((r, i) => {
        const human = Boolean(r.human);
        const waits = Boolean(r.needsHuman) && !human;
        const title = human
          ? `${r.key}: ${r.score != null ? r.score : '—'} · ${t('bench.cell.ax.human')}`
          : r.score != null
            ? `${r.key}: ${r.score}`
            : `${r.reason ?? t('bench.cell.ax.noData')}${r.note ? ` — ${r.note}` : ''}${
                waits ? ` — ${t('bench.cell.ax.waitsHuman')}` : ''
              }`;
        const cls = judgeFailed
          ? 'axm j-fail'
          : human
            ? 'axm human'
            : waits
              ? 'axm wait'
              : r.score != null
                ? 'axm'
                : 'axm j-off';
        const style = !judgeFailed && !human && r.score != null ? { background: scoreColor(r.score) } : undefined;
        const clickable = Boolean(onSquareClick);
        return (
          <Tooltip key={i} title={title} placement="top">
            <span
              className={cls}
              style={style}
              role={clickable ? 'button' : undefined}
              tabIndex={clickable ? 0 : undefined}
              aria-label={clickable ? title : undefined}
              onClick={clickable ? () => onSquareClick?.(r) : undefined}
              onKeyDown={
                clickable
                  ? (event) => {
                      if (event.key === 'Enter' || event.key === ' ') {
                        event.preventDefault();
                        onSquareClick?.(r);
                      }
                    }
                  : undefined
              }
            />
          </Tooltip>
        );
      })}
    </span>
  );
}
