import { Button, Card, Tabs, Typography } from 'antd';
import { LeftOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { PolledRunLike } from '@domains/runtime/run-detail';
import { DebugRunOverviewPanel } from './DebugRunOverviewPanel';
import { RunsSidePanel, type RunListItem } from './RunsSidePanel';

const { Text } = Typography;

export interface DebugRunSidePanelProps {
  activeTab: 'runs' | 'run';
  onTabChange: (key: 'runs' | 'run') => void;
  runs: RunListItem[];
  run: PolledRunLike | null;
  selectedRunId: string | null;
  projectNameById: Map<string, string>;
  onSelectRun: (runId: string) => void;
  onHide: () => void;
}

export function DebugRunSidePanel({
  activeTab, onTabChange, runs, run, selectedRunId, projectNameById, onSelectRun, onHide,
}: DebugRunSidePanelProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <Card className="flow-debugger-side-card run-console-debug-run-card debug-run-tabs-card">
      <div className="flow-debugger-panel-head">
        <Text strong style={{ fontSize: 12 }}>{t('runConsole.panelRun')}</Text>
        <Button className="flow-debugger-hide-btn" type="text" size="small" icon={<LeftOutlined />}
          onClick={onHide} title={t('runConsole.collapse')} aria-label={t('runConsole.ariaCollapsePanel', { panel: t('runConsole.panelRun') })} />
      </div>
      <Tabs
        className="debug-run-tabs"
        activeKey={activeTab}
        onChange={(key) => onTabChange(key as 'runs' | 'run')}
        items={[
          { key: 'runs', label: t('flowDebug.panelRuns'), children: (
            <RunsSidePanel runs={runs} selectedRunId={selectedRunId} projectNameById={projectNameById}
              onSelectRun={onSelectRun} />
          ) },
          { key: 'run', label: t('runConsole.panelRun'), children: (
            <DebugRunOverviewPanel run={run} selectedRunId={selectedRunId}
              projectName={run?.project_id ? projectNameById.get(run.project_id) : null} />
          ) },
        ]}
      />
    </Card>
  );
}
