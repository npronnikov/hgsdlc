/**
 * RunInfoTab + RunTakeoverTab — state-less вкладки run-level панели NodeDetailPanel.
 *
 *   - RunInfoTab:     Descriptions с User Request / Status / Branches / ACP / Errors
 *                     + изолированный RunElapsed-тикер (1сек) для поля Elapsed.
 *   - RunTakeoverTab: Descriptions с takeover-полями (status === 'human_takeover').
 *
 * Источник: frontend/src/components/run/NodeDetailPanel.jsx → run-level табы
 * run-info / takeover (строки 828-925).
 */

import { useEffect, useState, type ReactNode } from 'react';
import { Button, Descriptions } from 'antd';
import { CopyOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import {
  formatRunConsoleUserRequest,
  StatusTag,
} from '@shared/index';
import { formatDateTime, type RunLike } from '../model';

function formatElapsedLabel(startedAt: unknown, finishedAt: unknown, nowTimestamp: number): string {
  if (!startedAt) {
    return '—';
  }
  const startedTimestamp = new Date(startedAt as string).getTime();
  if (!Number.isFinite(startedTimestamp)) {
    return '—';
  }
  const finishedTimestamp = finishedAt ? new Date(finishedAt as string).getTime() : NaN;
  const effectiveEnd = Number.isFinite(finishedTimestamp) ? finishedTimestamp : nowTimestamp;
  const diffMs = Math.max(0, effectiveEnd - startedTimestamp);
  const totalSeconds = diffMs / 1000;
  const safeSeconds = Math.max(0, Number.isFinite(totalSeconds) ? Math.floor(totalSeconds) : 0);
  const hours = Math.floor(safeSeconds / 3600);
  const minutes = Math.floor((safeSeconds % 3600) / 60);
  const seconds = safeSeconds % 60;
  if (hours > 0) {
    return `${hours}:${String(minutes).padStart(2, '0')}:${String(seconds).padStart(2, '0')}`;
  }
  return `${minutes}:${String(seconds).padStart(2, '0')}`;
}

// Изолированный тикер длительности run: ре-рендерится раз в секунду только сам,
// чтобы не дёргать тяжёлые Monaco-Editor-ы в sibling-табах.
function RunElapsed({
  startedAt,
  finishedAt,
  active,
}: {
  startedAt: string | null | undefined;
  finishedAt: string | null | undefined;
  active: boolean;
}): JSX.Element {
  const enabled = active && Boolean(startedAt) && !finishedAt;
  const [nowTimestamp, setNowTimestamp] = useState<number>(() => Date.now());
  useEffect(() => {
    if (!enabled) {
      return undefined;
    }
    const id = window.setInterval(() => setNowTimestamp(Date.now()), 1000);
    return () => window.clearInterval(id);
  }, [enabled]);
  return <span className="mono">{formatElapsedLabel(startedAt, finishedAt, nowTimestamp)}</span>;
}

export interface RunInfoTabProps {
  run: RunLike | null;
  isRunActive: boolean;
  hasUserRequest: boolean;
  copyFullUserRequest: () => void | Promise<void>;
  recoverRunLoading: boolean;
  onRecoverRun: () => void;
}

export function RunInfoTab({
  run,
  isRunActive,
  hasUserRequest,
  copyFullUserRequest,
  recoverRunLoading,
  onRecoverRun,
}: RunInfoTabProps): ReactNode {
  const { t } = useTranslation();
  const runStartedAtLabel = formatDateTime(run?.started_at);
  return (
    <Descriptions size="small" column={1} bordered>
      <Descriptions.Item label={t('runInfo.userRequest')}>
        <span className="node-detail-user-request">
          <span>{formatRunConsoleUserRequest(run?.feature_request)}</span>
          <Button
            aria-label={t('runInfo.copyFullUserRequest')}
            className="node-detail-user-request-copy"
            disabled={!hasUserRequest}
            icon={<CopyOutlined />}
            onClick={copyFullUserRequest}
            size="small"
            title={t('runInfo.copyFullUserRequest')}
            type="text"
          />
        </span>
      </Descriptions.Item>
      <Descriptions.Item label={t('runInfo.runStatus')}>
        {run?.status ? <StatusTag value={run.status} /> : '—'}
      </Descriptions.Item>
      <Descriptions.Item label={t('runInfo.currentNode')}>
        <span className="mono">{run?.current_node_id || '—'}</span>
      </Descriptions.Item>
      <Descriptions.Item label={t('runInfo.workflow')}>
        <span className="mono">{run?.flow_canonical_name || '—'}</span>
      </Descriptions.Item>
      <Descriptions.Item label={t('runInfo.targetBranch')}>
        <span className="mono">{run?.target_branch || '—'}</span>
      </Descriptions.Item>
      <Descriptions.Item label={t('runInfo.workBranch')}>
        <span className="mono">{run?.work_branch || '—'}</span>
      </Descriptions.Item>
      <Descriptions.Item label={t('runInfo.startedAt')}>
        <span className="mono">{runStartedAtLabel}</span>
      </Descriptions.Item>
      <Descriptions.Item label={t('runInfo.elapsed')}>
        <RunElapsed
          startedAt={run?.started_at}
          finishedAt={run?.finished_at}
          active={isRunActive}
        />
      </Descriptions.Item>
      <Descriptions.Item label={t('runInfo.publishMode')}>
        {run?.publish_mode ? <StatusTag value={run.publish_mode} /> : '—'}
      </Descriptions.Item>
      <Descriptions.Item label={t('runInfo.acpProcess')}>
        {run?.acp_process_status ? <StatusTag value={run.acp_process_status} /> : '—'}
      </Descriptions.Item>
      <Descriptions.Item label={t('runInfo.acpCommand')}>
        <span className="mono">{run?.acp_process_command || '—'}</span>
      </Descriptions.Item>
      <Descriptions.Item label={t('runInfo.acpPid')}>
        <span className="mono">{run?.acp_process_pid || '—'}</span>
      </Descriptions.Item>
      {run?.status === 'crashed' && (
        <Descriptions.Item label={t('runInfo.recovery')}>
          <Button type="primary" onClick={onRecoverRun} loading={recoverRunLoading}>
            {t('runInfo.recoverRun')}
          </Button>
        </Descriptions.Item>
      )}
      {run?.error_code && (
        <Descriptions.Item label={t('runInfo.errorCode')}>
          <span className="mono">{run.error_code}</span>
        </Descriptions.Item>
      )}
      {run?.error_message && (
        <Descriptions.Item label={t('runInfo.errorMessage')}>
          {run.error_message}
        </Descriptions.Item>
      )}
    </Descriptions>
  );
}

export interface RunTakeoverTabProps {
  takeoverPayload: Record<string, unknown>;
}

export function RunTakeoverTab({ takeoverPayload }: RunTakeoverTabProps): ReactNode {
  const { t } = useTranslation();
  return (
    <Descriptions size="small" column={1} bordered>
      <Descriptions.Item label={t('runInfo.branch')}>
        <span className="mono">{String(takeoverPayload.takeover_branch || '—')}</span>
      </Descriptions.Item>
      <Descriptions.Item label={t('runInfo.baseHead')}>
        <span className="mono">{String(takeoverPayload.takeover_base_head_sha || '—')}</span>
      </Descriptions.Item>
      <Descriptions.Item label={t('runInfo.startedBy')}>
        <span className="mono">{String(takeoverPayload.takeover_started_by || '—')}</span>
      </Descriptions.Item>
      <Descriptions.Item label={t('runInfo.startedAt')}>
        <span className="mono">{formatDateTime(takeoverPayload.takeover_started_at)}</span>
      </Descriptions.Item>
    </Descriptions>
  );
}
