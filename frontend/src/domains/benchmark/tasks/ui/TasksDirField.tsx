/**
 * TasksDirField — поле «Каталог задач (bench.tasks_dir)» в настройках проекта:
 * PUT /api/benchmark/projects/{id}/tasks-dir; после установки задачи
 * переиндексируются (проект попадает в список мастера запуска). Отчёт
 * индексации (O03) показывается под полем: частичный/полный отказ с
 * per-task причинами, без необратимого усечения.
 */

import { useTranslation } from 'react-i18next';
import { Alert, Button, Input, Tooltip } from 'antd';
import { InfoCircleOutlined } from '@ant-design/icons';
import { useTasksDir } from '../hooks/useTasksDir';

export function TasksDirField({ projectId }: { projectId: string | undefined }): JSX.Element {
  const { t } = useTranslation();
  const { value, setValue, saving, save, report } = useTasksDir(projectId);
  const errors = report?.errors ?? [];

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 8, maxWidth: 560 }}>
      <div style={{ display: 'flex', gap: 8 }}>
        <Input
          value={value}
          placeholder={t('bench.tasksDir.placeholder')}
          onChange={(e) => setValue(e.target.value)}
          prefix={(
            <Tooltip title={t('bench.tasksDir.hint')}>
              <InfoCircleOutlined style={{ color: 'rgba(0,0,0,.45)' }} />
            </Tooltip>
          )}
          style={{ maxWidth: 420 }}
        />
        <Button loading={saving} disabled={!projectId || !value.trim()} onClick={() => void save()}>
          {t('bench.tasksDir.save')}
        </Button>
      </div>
      {errors.length > 0 && (
        <Alert
          type={report?.status === 'failed' ? 'error' : 'warning'}
          showIcon
          message={report?.status === 'failed'
            ? t('bench.tasksDir.indexFailed', { count: errors.length })
            : t('bench.tasksDir.indexPartial', {
              indexed: report?.indexed ?? 0,
              skipped: report?.skipped ?? errors.length,
            })}
          description={(
            <ul style={{ margin: 0, paddingLeft: '1.2em', whiteSpace: 'pre-wrap' }}>
              {errors.map((error) => (
                <li key={`${error.taskKey}-${error.code}`}>
                  {error.taskKey}: {error.message}
                </li>
              ))}
            </ul>
          )}
        />
      )}
    </div>
  );
}
