import { useMemo, useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { Card, Empty, Input, List, Space, Typography } from 'antd';
import { HeaderActionsPortal } from '@app/shell';
import { useRunAuditEvents } from '../hooks';

const { Title } = Typography;

/**
 * AuditAgentPage — порт frontend/src/pages/AuditAgent.jsx (1:1).
 *
 * Audit-журнал агента (только actor_type === 'agent'). Фильтр по node_id в payload.
 */
export function AuditAgentPage(): JSX.Element {
  const { t } = useTranslation();
  const [searchParams] = useSearchParams();
  const runId = searchParams.get('runId');
  const { events: allEvents } = useRunAuditEvents({ runId });
  const events = useMemo(
    () => allEvents.filter((item) => item.actor_type === 'agent'),
    [allEvents],
  );
  const [nodeFilter, setNodeFilter] = useState('');

  const filtered = useMemo(() => {
    if (!nodeFilter.trim()) {
      return events;
    }
    const query = nodeFilter.trim().toLowerCase();
    return events.filter((event) => String(event.payload?.node_id || '').toLowerCase().includes(query));
  }, [events, nodeFilter]);

  if (!runId) {
    return <Empty description={t('audit.addRunIdAgent')} />;
  }

  return (
    <div>
      <div className="page-header">
        <Title level={3} style={{ margin: 0 }}>{t('route.auditAgent')}</Title>
      </div>
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Space>
            <Input placeholder={t('audit.nodeIdFilter')} value={nodeFilter} onChange={(e) => setNodeFilter(e.target.value)} />
          </Space>
        </div>
      </HeaderActionsPortal>
      <Card>
        <List
          dataSource={filtered}
          renderItem={(item) => (
            <List.Item>
              <List.Item.Meta
                title={item.event_type}
                description={`${t('audit.seqLabel')} ${item.sequence_no} · ${item.event_time}`}
              />
            </List.Item>
          )}
        />
      </Card>
    </div>
  );
}

export default AuditAgentPage;
