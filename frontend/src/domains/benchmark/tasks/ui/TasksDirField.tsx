/**
 * TasksDirField — поле «Каталог задач (bench.tasks_dir)» в настройках проекта:
 * PUT /api/benchmark/projects/{id}/tasks-dir; после установки задачи
 * переиндексируются (проект попадает в список мастера запуска).
 */

import { useTranslation } from 'react-i18next';
import { Button, Input, Tooltip } from 'antd';
import { InfoCircleOutlined } from '@ant-design/icons';
import { useTasksDir } from '../hooks/useTasksDir';

export function TasksDirField({ projectId }: { projectId: string | undefined }): JSX.Element {
  const { t } = useTranslation();
  const { value, setValue, saving, save } = useTasksDir(projectId);

  return (
    <div style={{ display: 'flex', gap: 8, maxWidth: 560 }}>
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
  );
}
