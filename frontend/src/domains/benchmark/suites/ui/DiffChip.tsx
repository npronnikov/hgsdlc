/**
 * Сложность задачи: цветная точка + слово (лёгкая/средняя/сложная).
 * Стили — bench.css (страницы мастера и деталки).
 */
import { useTranslation } from 'react-i18next';
import type { TaskDiff } from '../model/types';

const DOT: Record<TaskDiff, string> = { easy: '#389e0d', medium: '#d48806', hard: '#cf1322' };

export function DiffChip({ diff }: { diff: TaskDiff }) {
  const { t } = useTranslation();
  return (
    <span className="diff-chip">
      <i style={{ background: DOT[diff] }} />
      {t(`bench.diff.${diff}`)}
    </span>
  );
}
