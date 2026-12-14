import { LoadingOutlined } from '@ant-design/icons';
import { Space, Typography } from 'antd';
import { useTranslation } from 'react-i18next';

export function ExecutionTimelineEmptyState({ runStatus }: { runStatus?: string }): JSX.Element {
  const { t } = useTranslation();
  let activity: string | undefined;
  switch (runStatus) {
    case 'created':
      activity = t('runConsole.timelinePreparingWorkspace');
      break;
    case 'queued':
    case 'running':
      activity = t('runConsole.timelineWaitingForFirstNode');
      break;
    case 'stopping':
      activity = t('runConsole.stopping');
      break;
  }

  return (
    <Space size={6} role="status">
      {activity && <LoadingOutlined spin aria-hidden="true" />}
      <Typography.Text type="secondary" style={{ fontSize: 12 }}>
        {activity ?? t('runConsole.noExecutionsYet')}
      </Typography.Text>
    </Space>
  );
}
