/**
 * useTasksDir — каталог задач проекта (bench.tasks_dir): подгружает сохранённое
 * значение (GET), сохраняет через PUT /api/benchmark/projects/{id}/tasks-dir;
 * после установки задачи переиндексируются.
 */

import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import { getProjectTasksDir, updateProjectTasksDir } from '../../suites/api/suitesApi';

export function useTasksDir(projectId: string | undefined) {
  const { t } = useTranslation();
  const [value, setValue] = useState('');
  const [saving, setSaving] = useState(false);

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
      await updateProjectTasksDir(projectId, dir);
      message.success(t('bench.tasksDir.savedToast'));
    } catch (err) {
      message.errorFrom(err as Error, t('bench.tasksDir.saveFailed'));
    } finally {
      setSaving(false);
    }
  }, [projectId, value, t]);

  return { value, setValue, saving, save };
}
