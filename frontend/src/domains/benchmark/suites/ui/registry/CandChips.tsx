/**
 * CandChips — скор-чипы кандидатов (макет §4.3 chipsHtml): глиф + fmtScore,
 * серая доля «n/M» при частичном итоге; тултип — средний балл по n из M задач.
 * Стили — bench.css (импортируется страницами; корень — под .bench-page).
 */

import { useTranslation } from 'react-i18next';
import { candColor, candGlyph } from '../../model/constants';
import { fmtScore, scoreColor } from '../../model/derived';
import type { SuiteStatus } from '../../model/types';

export interface CandChipsProps {
  status: SuiteStatus;
  /** средний балл по кандидату (null = итога нет). */
  avgByCand: ReadonlyArray<number | null>;
  /** по скольким задачам посчитан балл кандидата. */
  nReady: readonly number[];
  tasksTotal: number;
}

export function CandChips({ status, avgByCand, nReady, tasksTotal }: CandChipsProps): JSX.Element {
  const { t } = useTranslation();
  const dim = status === 'running' || status === 'evaluating';
  return (
    <div className={`chipsrow${dim ? ' dim' : ''}`}>
      {avgByCand.map((score, i) => {
        const n = nReady[i] ?? tasksTotal;
        const frac = n < tasksTotal && score != null ? `${n}/${tasksTotal}` : null;
        return (
          <div
            key={i}
            className="cslot"
            title={t('bench.registry.chipHint', {
              defaultValue: 'средний балл по {{n}} из {{m}} задач',
              n,
              m: tasksTotal,
            })}
          >
            <span className="chip">
              <span className="gly" style={{ color: candColor(i) }}>
                {candGlyph(i)}
              </span>
              <span style={score != null ? { color: scoreColor(score) } : undefined}>
                {fmtScore(score)}
              </span>
              {score != null && <span className="of5">{t('bench.suite.scoreOutOf5')}</span>}
              {frac && <span className="frac">{frac}</span>}
            </span>
          </div>
        );
      })}
    </div>
  );
}
