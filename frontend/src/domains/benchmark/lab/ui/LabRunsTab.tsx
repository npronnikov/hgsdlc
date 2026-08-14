/**
 * LabRunsTab — карточка «Runs» (левая колонка Lab).
 *
 * State-less: всё приходит из useBenchmarkLab через Props.
 *
 * Порт из pages/BenchmarkLab.jsx:1400-1486. DOM/className/data-testid 1:1 с v1.
 */

import { Button, Card, List, Space, Tag, Typography } from 'antd';
import { EyeInvisibleOutlined, RedoOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { formatDate } from '@shared/index';
import { ACTIVE_BENCHMARK_RUN_STATUSES } from '@domains/benchmark/lib';
import type { LabBenchRun } from '../model';
import { BENCH_LAB_RUN_CHIP_COLORS } from '../model';

const { Text } = Typography;

interface LabRunsTabProps {
  runs: LabBenchRun[];
  selectedRunId: string | null;
  starting: boolean;
  onHide: () => void;
  onSelectRun: (id: string) => void;
  onRerun: (run: LabBenchRun) => void;
}

export function LabRunsTab({
  runs,
  selectedRunId,
  starting,
  onHide,
  onSelectRun,
  onRerun,
}: LabRunsTabProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <Card
      className="bench-lab-card bench-lab-card--runs"
      size="small"
      title={(
        <div className="flow-debugger-panel-head flow-debugger-panel-head--card-title">
          <Text strong style={{ fontSize: 12 }}>{t('benchmark.panelRuns')}</Text>
          <Space size={4}>
            <Button
              className="flow-debugger-hide-btn"
              type="text"
              size="small"
              icon={<EyeInvisibleOutlined />}
              onClick={onHide}
              aria-label={t('benchmark.hideRunsPanel')}
              title={t('benchmark.hideRunsPanel')}
            />
          </Space>
        </div>
      )}
    >
      <div className="bench-lab-card-content">
        <List
          size="small"
          dataSource={runs}
          locale={{ emptyText: t('benchmark.noRunsYet') }}
          renderItem={(run, idx) => {
            const isSelected = run.id === selectedRunId;
            const normalizedStatus = String(run.status || '').toUpperCase();
            const isRunActive = ACTIVE_BENCHMARK_RUN_STATUSES.includes(normalizedStatus);
            const isCompleted = normalizedStatus === 'COMPLETED';
            const borderColor = ['WAITING_COMPARISON', 'WAITING_GATE', 'WAITING_PUBLISH'].includes(normalizedStatus)
              ? '#fa8c16'
              : '#1677ff';
            return (
              <List.Item
                className={isSelected ? 'debugger-run-item--selected' : undefined}
                style={{
                  padding: '4px 12px 4px 9px',
                  cursor: 'pointer',
                  borderLeft: isRunActive ? `3px solid ${borderColor}` : '3px solid transparent',
                }}
                onClick={() => onSelectRun(run.id)}
              >
                <Space direction="vertical" size={0} style={{ width: '100%' }}>
                  <Space size={4}>
                    <Text style={{ fontSize: 12 }} ellipsis>
                      #{runs.length - idx}
                    </Text>
                    <Tag
                      className={`status-chip ${isCompleted ? 'status-chip-ok' : 'status-chip-neutral'}`}
                      style={{ margin: 0 }}
                    >
                      {isCompleted ? t('benchmark.completedTag') : t('benchmark.notCompletedTag')}
                    </Tag>
                    {run.source_run_id && (
                      <Tag color={BENCH_LAB_RUN_CHIP_COLORS.rerun} style={{ margin: 0, fontSize: 10 }}>{t('benchmark.rerunTag')}</Tag>
                    )}
                  </Space>
                  <Text type="secondary" style={{ fontSize: 11 }} ellipsis>
                    {run.artifact_id || '—'}
                    {` ${t('benchmark.vs')} `}
                    {run.artifact_id_b || t('benchmark.controlFallback')}
                  </Text>
                  <div className="bench-lab-run-item-meta">
                    <span>{formatDate(run.created_at)}</span>
                    {isSelected && (
                      <Button
                        size="small"
                        icon={<RedoOutlined />}
                        type="text"
                        onClick={(e) => { e.stopPropagation(); onRerun(run); }}
                        loading={starting}
                        title={t('benchmark.rerunTooltip')}
                      >
                        {t('benchmark.rerun')}
                      </Button>
                    )}
                  </div>
                </Space>
              </List.Item>
            );
          }}
        />
      </div>
    </Card>
  );
}
