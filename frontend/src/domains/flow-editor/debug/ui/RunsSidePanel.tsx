/**
 * RunsSidePanel — левая боковая панель со списком debug-runs. Порт строк
 * 1168-1222 v1 (Card flow-debugger-side-card--runs).
 *
 * Не владеет state — все props из композитора. DOM/className 1:1 с v1.
 */

import { Button, Card, List, Space, Typography, Badge } from 'antd';
import { EyeInvisibleOutlined, ReloadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';

import { ACTIVE_RUN_STATUSES, runStatusColor } from '../lib/flowDebuggerFormat';
import { RunListElapsed } from './RunListElapsed';

const { Text } = Typography;

export interface RunListItem {
  run_id: string;
  status?: string;
  started_at?: string | null;
  finished_at?: string | null;
  created_at?: string;
  project_id?: string;
}

export interface RunsSidePanelProps {
  runs: RunListItem[];
  selectedRunId: string | null;
  projectNameById: Map<string, string>;
  onSelectRun: (runId: string) => void;
  onRefresh: () => void;
  onHide: () => void;
}

export function RunsSidePanel({
  runs,
  selectedRunId,
  projectNameById,
  onSelectRun,
  onRefresh,
  onHide,
}: RunsSidePanelProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <Card className="flow-debugger-side-card flow-debugger-side-card--runs">
      <div className="flow-debugger-panel-head">
        <Text strong style={{ fontSize: 12 }}>{t('flowDebug.panelRuns')}</Text>
        <Space size={4}>
          <Button size="small" type="text" icon={<ReloadOutlined />} onClick={onRefresh} />
          <Button
            className="flow-debugger-hide-btn"
            type="text"
            size="small"
            icon={<EyeInvisibleOutlined />}
            onClick={onHide}
            title={t('flowDebug.hide')}
            aria-label={t('flowDebug.ariaHideRunsPanel')}
          />
        </Space>
      </div>
      <div style={{ flex: 1, minHeight: 0, overflowY: 'auto' }}>
        <List
          size="small"
          dataSource={runs}
          locale={{ emptyText: t('flowDebug.emptyNoRuns') }}
          renderItem={(r) => {
            const isRunActive = (ACTIVE_RUN_STATUSES as readonly string[]).includes(String(r.status || ''));
            const borderColor = ['waiting_gate', 'human_takeover', 'waiting_publish'].includes(String(r.status || ''))
              ? '#fa8c16'
              : '#1677ff';
            const runProjectName = r.project_id ? projectNameById.get(r.project_id) : null;
            return (
              <List.Item
                className={r.run_id === selectedRunId ? 'debugger-run-item--selected' : undefined}
                style={{
                  padding: '4px 12px 4px 9px',
                  cursor: 'pointer',
                  borderLeft: isRunActive ? `3px solid ${borderColor}` : '3px solid transparent',
                }}
                onClick={() => onSelectRun(r.run_id)}
              >
                <Space direction="vertical" size={0} style={{ width: '100%' }}>
                  <Space size={4}>
                    <Badge status={runStatusColor(r.status)} />
                    <Text style={{ fontSize: 12 }} ellipsis>
                      #{r.run_id?.slice(-6)}
                      {runProjectName ? ` · ${runProjectName}` : ''}
                    </Text>
                  </Space>
                  <Text type="secondary" style={{ fontSize: 11 }}>
                    <RunListElapsed createdAt={r.created_at} active={isRunActive} />
                  </Text>
                </Space>
              </List.Item>
            );
          }}
        />
      </div>
    </Card>
  );
}
