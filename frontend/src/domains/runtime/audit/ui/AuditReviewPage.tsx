import { useMemo } from 'react';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { Card, Empty, List, Typography } from 'antd';
import { StatusTag } from '@shared/index';
import { useRunAuditEvents } from '../hooks';

const { Title } = Typography;

/**
 * AuditReviewPage — порт frontend/src/pages/AuditReview.jsx (1:1).
 *
 * Audit-журнал review-событий (gate_approved / gate_rework_requested). Без фильтра.
 */
export function AuditReviewPage(): JSX.Element {
  const { t } = useTranslation();
  const [searchParams] = useSearchParams();
  const runId = searchParams.get('runId');
  const { events } = useRunAuditEvents({ runId });
  const items = useMemo(
    () => events.filter(
      (event) => event.event_type === 'gate_approved' || event.event_type === 'gate_rework_requested',
    ),
    [events],
  );

  if (!runId) {
    return <Empty description={t('audit.addRunIdReview')} />;
  }

  return (
    <div>
      <div className="page-header">
        <Title level={3} style={{ margin: 0 }}>{t('route.auditReview')}</Title>
      </div>
      <Card>
        <List
          dataSource={items}
          renderItem={(item) => (
            <List.Item>
              <List.Item.Meta
                title={item.event_type}
                description={`${item.actor_id || t('common.unknown')} · ${item.event_time}`}
              />
              <StatusTag value={item.event_type === 'gate_approved' ? 'approved' : 'rework_requested'} />
            </List.Item>
          )}
        />
      </Card>
    </div>
  );
}

export default AuditReviewPage;
