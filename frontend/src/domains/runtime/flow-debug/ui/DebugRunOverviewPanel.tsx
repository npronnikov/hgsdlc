import { Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { StatusTag } from '@shared/index';
import type { PolledRunLike } from '@domains/runtime/run-detail';
import { formatTokenCount, resolveWorkflowConfigAgent } from '@domains/runtime/lib';

const { Text } = Typography;

export interface DebugRunOverviewPanelProps {
  run: PolledRunLike | null;
  selectedRunId: string | null;
  projectName?: string | null;
}

export function DebugRunOverviewPanel({ run, selectedRunId, projectName }: DebugRunOverviewPanelProps): JSX.Element {
  const { t } = useTranslation();
  if (!selectedRunId) {
    return <Text type="secondary">{t('flowDebug.emptyNoRuns')}</Text>;
  }

  const modelResolution = run?.model_resolution as { selected_model?: string } | undefined;
  const tokenUsage = run?.token_usage as { input_tokens?: number; output_tokens?: number; total_tokens?: number } | undefined;
  const auditEvents = run?.audit_events;
  const gateStatus = (run?.current_gate as { status?: string } | null)?.status;
  const workerName = run?.worker_id === 'worker_solo' ? t('settingsPage.serverState.workerSolo') : run?.worker_id;
  const rows = [
    { key: 'section-live', section: t('runConsole.sectionLive') },
    { key: 'status', label: t('runConsole.runStatus'), tone: 'status', value: run?.status ? <StatusTag value={run.status} /> : '—' },
    ...(modelResolution ? [{ key: 'model', label: t('runConsole.selectedModel'), tone: 'status', value: modelResolution.selected_model || '—' }] : []),
    { key: 'type', label: t('runConsole.runType'), value: 'debug' },
    { key: 'node', label: t('runConsole.currentNode'), value: run?.current_node_id || '—' },
    { key: 'gate', label: t('runConsole.currentGate'), tone: run?.current_gate ? 'gate' : undefined,
      value: gateStatus ? <StatusTag value={gateStatus} /> : '—' },
    { key: 'team', label: t('runConsole.team'), value: String(run?.team_name || '—') },
    { key: 'section-context', section: t('runConsole.sectionContext') },
    { key: 'workflow', label: t('runInfo.workflow'), value: run?.flow_canonical_name || '—' },
    { key: 'project', label: t('runConsole.project'), value: projectName || run?.project_id || '—' },
    { key: 'worker', label: t('runConsole.workerOwner'), value: <span title={run?.worker_id ?? undefined}>{workerName || '—'}</span> },
    { key: 'workspace', label: t('runConsole.workspace'), value: String(run?.workspace_root || '—') },
    { key: 'agent', label: t('runConsole.workflowConfigAgent'),
      value: resolveWorkflowConfigAgent(run as Parameters<typeof resolveWorkflowConfigAgent>[0]) },
    { key: 'tokens', label: t('runDetail.tokenUsage'), tone: 'metric', value: tokenUsage
      ? `${t('runDetail.tokenIn')} ${formatTokenCount(tokenUsage.input_tokens)} · ${t('runDetail.tokenOut')} ${formatTokenCount(tokenUsage.output_tokens)} · ${t('runDetail.tokenTotal')} ${formatTokenCount(tokenUsage.total_tokens)}`
      : '—' },
    { key: 'audit', label: t('runConsole.auditEvents'), tone: 'metric',
      value: Array.isArray(auditEvents) ? String(auditEvents.length) : '—' },
  ];

  return (
    <div className="run-console-debug-run-body">
      {rows.map((row) => ('section' in row && row.section ? (
        <div key={row.key} className="run-console-debug-run-section"><span>{row.section}</span></div>
      ) : (
        <div key={row.key} className={`run-console-debug-run-row${row.tone ? ` is-${row.tone}` : ''}`}>
          <div className="run-console-debug-run-label">{row.label}</div>
          <div className="run-console-debug-run-value mono">{row.value}</div>
        </div>
      )))}
    </div>
  );
}
