/**
 * useTasksDir — каталог задач проекта (bench.tasks_dir): подгружает сохранённое
 * значение (GET), сохраняет через PUT /api/benchmark/projects/{id}/tasks-dir
 * с opt-in отчётом индексации (O01/O03): success только для полного успеха,
 * partial/failure различаются и показывают per-task причины.
 */

import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import { getProjectTasksDir, updateProjectTasksDir } from '../../suites/api/suitesApi';
import type { BenchIndexReport } from '../../suites/api/suitesApi';

export function useTasksDir(projectId: string | undefined) {
  const { t } = useTranslation();
  const [value, setValue] = useState('');
  const [saving, setSaving] = useState(false);
  const [report, setReport] = useState<BenchIndexReport | null>(null);

  useEffect(() => {
    if (!projectId) return;
    let alive = true;
    getProjectTasksDir(projectId)
      .then((data) => {
        if (alive) setValue(data.benchTasksDir ?? '');
      })
      .catch(() => {
        // поле начнётся пустым — сохранение всё равно перезапишет целиком
      });
    return () => {
      alive = false;
    };
  }, [projectId]);

  const save = useCallback(async (): Promise<void> => {
    const dir = value.trim();
    if (!projectId || !dir) return;
    setSaving(true);
    try {
      const result = await updateProjectTasksDir(projectId, dir);
      const indexReport = result?.indexReport ?? null;
      setReport(indexReport);
      const errors = indexReport?.errors ?? [];
      if (!indexReport || indexReport.status === 'completed') {
        // legacy backend без отчёта — прежняя семантика; completed — все задачи проиндексированы
        message.success(t('bench.tasksDir.savedToast'));
      } else if (indexReport.status === 'completed_with_errors') {
        message.warning(t('bench.tasksDir.indexPartial', {
          indexed: indexReport.indexed ?? 0,
          skipped: indexReport.skipped ?? errors.length,
        }));
      } else {
        message.error(t('bench.tasksDir.indexFailed', { count: errors.length }));
      }
    } catch (err) {
      // top-level отказ (каталог недоступен) — введённое значение сохранено в поле
      message.errorFrom(err as Error, t('bench.tasksDir.saveFailed'));
    } finally {
      setSaving(false);
    }
  }, [projectId, value, t]);

  return { value, setValue, saving, save, report };
}
