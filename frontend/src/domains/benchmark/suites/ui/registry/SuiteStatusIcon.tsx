/**
 * Иконка статуса эксперимента (макет §2.2 statusChip): только иконка в тултипе —
 * пульс-точка идёт / ✓ завершён / ✕ провален / — отменён. Стили — bench.css.
 */

import { Tooltip } from 'antd';
import { useTranslation } from 'react-i18next';
import { UI_STATUS } from '../../model/constants';
import type { SuiteStatus } from '../../model/types';

const MARKS = { ok: '✓', err: '✕', off: '—' } as const;

export function SuiteStatusIcon({ status }: { status: SuiteStatus }): JSX.Element {
  const { t } = useTranslation();
  const st = UI_STATUS[status];
  if (!st) {
    return (
      <Tooltip title={status}>
        <span>·</span>
      </Tooltip>
    );
  }
  return (
    <Tooltip title={t(`bench.suite.status.${status}`)}>
      <span className="st-ic" style={st.icon === 'dot' ? undefined : { color: st.color }}>
        {st.icon === 'dot' ? <span className="dot" /> : MARKS[st.icon]}
      </span>
    </Tooltip>
  );
}
