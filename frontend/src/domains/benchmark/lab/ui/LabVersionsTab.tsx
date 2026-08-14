/**
 * LabVersionsTab — карточка «Versions» (левая колонка Lab).
 *
 * State-less: всё приходит из useBenchmarkLab через Props.
 *
 * Порт из pages/BenchmarkLab.jsx:1317-1398. DOM/className/data-testid 1:1 с v1.
 */

import { Button, Card, List, Space, Tag, Typography } from 'antd';
import { EyeInvisibleOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { LabBenchCase, LabBenchRun, LabSkillVersion, LabSide, LabVersionEntry } from '../model';
import {
  formatNoArtifactLabel,
  resolveEffectiveVersionId,
  resolveReadableVersion,
} from '../model';

const { Text } = Typography;

interface LabVersionsTabProps {
  benchCase: LabBenchCase | null;
  selectedRun: LabBenchRun | null;
  versionsA: LabSkillVersion[];
  versionsB: LabSkillVersion[];
  versionAId: string | null;
  versionBId: string | null;
  onHide: () => void;
  applyVersionSelection: (side: LabSide, nextVersionId: string | null, nextLabel: string) => void;
}

function buildVersionEntries(
  versions: LabSkillVersion[],
  t: (key: string, options?: Record<string, unknown>) => string,
): LabVersionEntry[] {
  return (versions || []).map((v) => ({
    key: v.version_id || '',
    label: resolveReadableVersion(v) || t('benchmark.unknownVersion'),
    status: String(v.status || '').toUpperCase(),
  }));
}

export function LabVersionsTab({
  benchCase,
  selectedRun,
  versionsA,
  versionsB,
  versionAId,
  versionBId,
  onHide,
  applyVersionSelection,
}: LabVersionsTabProps): JSX.Element {
  const { t } = useTranslation();
  const artifactTypeForLabels = selectedRun?.artifact_type || benchCase?.artifact_type;
  const artifactALabel =
    selectedRun?.artifact_id || benchCase?.artifact_id || formatNoArtifactLabel(artifactTypeForLabels, t);
  const artifactBLabel =
    selectedRun?.artifact_id_b
    || benchCase?.artifact_id_b
    || formatNoArtifactLabel(artifactTypeForLabels, t);
  const selectedAKey = resolveEffectiveVersionId(versionAId, versionsA) || '';
  const selectedBKey = resolveEffectiveVersionId(versionBId, versionsB) || '';

  const entriesA = buildVersionEntries(versionsA, t);
  const entriesB = buildVersionEntries(versionsB, t);

  const renderVersionList = (
    label: string,
    entries: LabVersionEntry[],
    selectedKey: string,
    side: LabSide,
  ): JSX.Element => (
    <div>
      <Text type="secondary" style={{ fontSize: 11 }}>
        {label}
      </Text>
      <List
        size="small"
        dataSource={entries}
        locale={{ emptyText: t('benchmark.noVersions') }}
        renderItem={(item) => (
          <List.Item
            className={selectedKey === item.key ? 'debugger-run-item--selected' : undefined}
            style={{ padding: '4px 8px', cursor: 'pointer' }}
            onClick={() => applyVersionSelection(side, item.key, item.label)}
          >
            <Space size={6}>
              <Tag color={item.status === 'DRAFT' ? 'orange' : 'green'} style={{ margin: 0, fontSize: 10 }}>
                {item.status}
              </Tag>
              <Text style={{ fontSize: 12 }}>{item.label}</Text>
            </Space>
          </List.Item>
        )}
      />
    </div>
  );

  return (
    <Card
      className="bench-lab-card bench-lab-card--versions"
      size="small"
      title={(
        <div className="flow-debugger-panel-head flow-debugger-panel-head--card-title">
          <Text strong style={{ fontSize: 12 }}>{t('benchmark.panelVersions')}</Text>
          <Button
            className="flow-debugger-hide-btn"
            type="text"
            size="small"
            icon={<EyeInvisibleOutlined />}
            onClick={onHide}
            aria-label={t('benchmark.hideVersionsPanel')}
            title={t('benchmark.hideVersionsPanel')}
          />
        </div>
      )}
    >
      <div className="bench-lab-card-content">
        <Space direction="vertical" size={10} style={{ width: '100%' }}>
          {renderVersionList(`A · ${artifactALabel}`, entriesA, selectedAKey, 'A')}
          {renderVersionList(`B · ${artifactBLabel}`, entriesB, selectedBKey, 'B')}
        </Space>
      </div>
    </Card>
  );
}
