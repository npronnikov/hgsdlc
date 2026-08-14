/**
 * Перенос frontend/src/pages/Artifacts.jsx (74 строки) — 1:1, без изменения контракта.
 *
 * Сетевую загрузку делегирует в hooks/useArtifacts.ts (машинная граница ui→api);
 * состояние выбора (selectedArtifactId) — локальный UI-state, остаётся здесь, как в v1.
 * data-testid сохранены дословно (R9): artifacts-empty, artifact-item-${key}.
 */

import { useEffect, useMemo, useState } from 'react';
import { Card, Col, Empty, List, Row, Typography } from 'antd';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { useArtifacts } from '../hooks';

const { Title } = Typography;

export function ArtifactsPage(): JSX.Element {
  const { t } = useTranslation();
  const [searchParams] = useSearchParams();
  const runId = searchParams.get('runId');
  const { artifacts } = useArtifacts(runId);
  const [selectedArtifactId, setSelectedArtifactId] = useState<string | null>(null);

  useEffect(() => {
    setSelectedArtifactId(artifacts[0]?.artifact_version_id || null);
  }, [artifacts]);

  const selected = useMemo(
    () => artifacts.find((item) => item.artifact_version_id === selectedArtifactId) || null,
    [artifacts, selectedArtifactId],
  );

  if (!runId) {
    return <Empty data-testid="artifacts-empty" description={t('inbox.addRunIdArtifacts')} />;
  }

  return (
    <div>
      <div className="page-header">
        <Title level={3} style={{ margin: 0 }}>{t('inbox.artifactsTitle')}</Title>
      </div>
      <Row gutter={[16, 16]}>
        <Col xs={24} lg={10}>
          <Card>
            <List
              dataSource={artifacts}
              renderItem={(item) => (
                <List.Item
                  data-testid={`artifact-item-${item.artifact_key}`}
                  onClick={() => setSelectedArtifactId(item.artifact_version_id)}
                  style={{ cursor: 'pointer' }}
                >
                  <List.Item.Meta
                    title={item.artifact_key}
                    description={`${item.node_id} · ${item.kind}`}
                  />
                </List.Item>
              )}
            />
          </Card>
        </Col>
        <Col xs={24} lg={14}>
          <Card>
            <Title level={5}>{t('inbox.preview')}</Title>
            <pre className="code-block">{JSON.stringify(selected || {}, null, 2)}</pre>
          </Card>
        </Col>
      </Row>
    </div>
  );
}

export default ArtifactsPage;
