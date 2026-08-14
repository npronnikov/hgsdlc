import { useEffect, useMemo, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { Card, Empty, Input, List, Space, Typography } from 'antd';
import { HeaderActionsPortal } from '@app/shell';
import { StatusTag } from '@shared/index';
import { readLastRunId, writeLastRunId, useRunAuditEvents } from '../hooks';

const { Title } = Typography;

/**
 * AuditRuntimePage — порт frontend/src/pages/AuditRuntime.jsx (1:1).
 *
 * Полный audit-журнал прогона (все actor_type). При отсутствии runId в URL берётся
 * последний открытый runId из localStorage (для повторного использования с Run Console).
 */
export function AuditRuntimePage(): JSX.Element {
  const { t } = useTranslation();
  const [searchParams] = useSearchParams();
  const runId = searchParams.get('runId') || readLastRunId();
  const { events } = useRunAuditEvents({ runId });
  const [filter, setFilter] = useState('');

  useEffect(() => {
    if (runId) {
      writeLastRunId(runId);
    }
  }, [runId]);

  const filteredEvents = useMemo(() => {
    if (!filter.trim()) {
      return events;
    }
    const query = filter.trim().toLowerCase();
    return events.filter((event) => event.event_type?.toLowerCase().includes(query));
  }, [events, filter]);

  if (!runId) {
    return <Empty description={t('audit.addRunIdRuntime')} />;
  }

  return (
    <div>
      <div className="page-header">
        <Title level={3} style={{ margin: 0 }}>{t('route.auditRuntime')}</Title>
      </div>
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Space>
            <Input placeholder={t('audit.eventFilter')} value={filter} onChange={(e) => setFilter(e.target.value)} />
          </Space>
        </div>
      </HeaderActionsPortal>
      <Card>
        <List
          dataSource={filteredEvents}
          renderItem={(item) => (
            <List.Item>
              <List.Item.Meta
                title={item.event_type}
                description={`${item.actor_type} · ${t('audit.seqLabel')} ${item.sequence_no}`}
              />
              <StatusTag value={item.actor_type} />
            </List.Item>
          )}
        />
      </Card>
    </div>
  );
}

export default AuditRuntimePage;
