/**
 * LabInfoTab — карточка «Run Info» (правая колонка Lab).
 *
 * State-less: всё приходит из useBenchmarkLab через Props.
 *
 * Порт из pages/BenchmarkLab.jsx:1547-1636. DOM/className/data-testid 1:1 с v1.
 */

import { Button, Card, Empty, Tag, Typography } from 'antd';
import { EyeInvisibleOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { formatDate } from '@shared/index';
import type { LabBenchRun } from '../model';
import {
  benchmarkRunStatusColor,
  formatWithoutArtifactShort,
  shortId,
} from '../model';

const { Text } = Typography;

interface LabInfoTabProps {
  selectedRun: LabBenchRun | null;
  headerProjectName: string | null;
  runInfoInstruction: string;
  onHide: () => void;
}

export function LabInfoTab({
  selectedRun,
  headerProjectName,
  runInfoInstruction,
  onHide,
}: LabInfoTabProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <Card
      className="bench-lab-card bench-lab-card--info"
      size="small"
      title={(
        <div className="flow-debugger-panel-head flow-debugger-panel-head--card-title">
          <Text strong style={{ fontSize: 12 }}>{t('benchmark.panelRunInfo')}</Text>
          <Button
            className="flow-debugger-hide-btn"
            type="text"
            size="small"
            icon={<EyeInvisibleOutlined />}
            onClick={onHide}
            aria-label={t('benchmark.hideRunInfoPanel')}
            title={t('benchmark.hideRunInfoPanel')}
          />
        </div>
      )}
    >
      <div className="bench-lab-card-content">
        {!selectedRun ? (
          <Empty description={t('benchmark.selectRun')} image={Empty.PRESENTED_IMAGE_SIMPLE} />
        ) : (
          <div className="bench-lab-info">
            <div className="bench-lab-info-section">
              <div className="bench-lab-info-row">
                <Text type="secondary">{t('benchmark.fieldStatus')}</Text>
                <Tag color={benchmarkRunStatusColor(selectedRun.status)}>
                  {String(selectedRun.status || '').toLowerCase()}
                </Tag>
              </div>
              <div className="bench-lab-info-row">
                <Text type="secondary">{t('benchmark.fieldProject')}</Text>
                <Text>{headerProjectName || '—'}</Text>
              </div>
              <div className="bench-lab-info-row">
                <Text type="secondary">{t('benchmark.fieldAgent')}</Text>
                <Text>{selectedRun.coding_agent || '—'}</Text>
              </div>
              <div className="bench-lab-info-row">
                <Text type="secondary">{t('benchmark.fieldInstruction')}</Text>
                <Text ellipsis style={{ maxWidth: 180 }}>{runInfoInstruction}</Text>
              </div>
            </div>
            <div className="bench-lab-info-divider" />
            <div className="bench-lab-info-section">
              <Text type="secondary" strong style={{ fontSize: 11, textTransform: 'uppercase' }}>{t('benchmark.launchParameters')}</Text>
              <div className="bench-lab-info-row">
                <Text type="secondary">{t('benchmark.runAArtifact')}</Text>
                <Text className="mono" style={{ fontSize: 11 }}>
                  {selectedRun.artifact_id || '—'}
                  {selectedRun.artifact_version_id && (
                    <span className="bench-lab-version-pin"> @{shortId(selectedRun.artifact_version_id)}</span>
                  )}
                </Text>
              </div>
              <div className="bench-lab-info-row">
                <Text type="secondary">{t('benchmark.runBArtifact')}</Text>
                <Text className="mono" style={{ fontSize: 11 }}>
                  {selectedRun.artifact_id_b || formatWithoutArtifactShort(selectedRun.artifact_type, t)}
                  {selectedRun.artifact_version_id_b && (
                    <span className="bench-lab-version-pin"> @{shortId(selectedRun.artifact_version_id_b)}</span>
                  )}
                </Text>
              </div>
              {selectedRun.source_run_id && (
                <div className="bench-lab-info-row">
                  <Text type="secondary">{t('benchmark.sourceRun')}</Text>
                  <Text className="mono" style={{ fontSize: 11 }}>{shortId(selectedRun.source_run_id)}</Text>
                </div>
              )}
            </div>
            <div className="bench-lab-info-divider" />
            <div className="bench-lab-info-section">
              <div className="bench-lab-info-row">
                <Text type="secondary">{t('benchmark.fieldCreated')}</Text>
                <Text style={{ fontSize: 11 }}>{formatDate(selectedRun.created_at)}</Text>
              </div>
              {selectedRun.completed_at && (
                <div className="bench-lab-info-row">
                  <Text type="secondary">{t('benchmark.fieldCompleted')}</Text>
                  <Text style={{ fontSize: 11 }}>{formatDate(selectedRun.completed_at)}</Text>
                </div>
              )}
            </div>
          </div>
        )}
      </div>
    </Card>
  );
}
