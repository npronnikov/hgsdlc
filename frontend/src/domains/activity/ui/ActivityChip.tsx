import { Tag } from 'antd';
import type { ReactNode } from 'react';
import type { ActivityTone } from '../model';

/** Чип в общем стиле статус-чипов платформы (status-chip-ok / -warn / -err / -info / -neutral). */
export function ActivityChip({ tone, children, testId }: { tone: ActivityTone; children: ReactNode; testId?: string }): JSX.Element {
  return <Tag className={`status-chip status-chip-${tone}`} data-testid={testId}>{children}</Tag>;
}
