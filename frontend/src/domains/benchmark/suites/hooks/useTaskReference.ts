/**
 * Просмотр эталона задачи (reference/ в каталоге): загрузка по клику на чип
 * в каталоге мастера, состояние — под модалку с файлами.
 */

import { useCallback, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import { getTaskReference } from '../api/suitesApi';
import type { ReferenceFiles, TaskDto } from '../model/types';

export interface UseTaskReferenceResult {
  /** задача открытой модалки (null — закрыта). */
  task: TaskDto | null;
  files: ReferenceFiles['files'];
  loading: boolean;
  open: (projectId: string, task: TaskDto) => void;
  close: () => void;
}

export function useTaskReference(): UseTaskReferenceResult {
  const { t } = useTranslation();
  const [task, setTask] = useState<TaskDto | null>(null);
  const [files, setFiles] = useState<ReferenceFiles['files']>([]);
  const [loading, setLoading] = useState(false);

  const open = useCallback(
    (projectId: string, nextTask: TaskDto) => {
      setTask(nextTask);
      setFiles([]);
      setLoading(true);
      getTaskReference(projectId, nextTask.id)
        .then((data) => setFiles(data.files))
        .catch((err: unknown) => {
          message.errorFrom(err, t('bench.wizard.referenceLoadFailed'));
          setTask(null);
        })
        .finally(() => setLoading(false));
    },
    [t],
  );

  const close = useCallback(() => setTask(null), []);

  return { task, files, loading, open, close };
}
