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
  const runStartedAtLabel = formatDateTime(run?.started_at);
  return (
    <Descriptions size="small" column={1} bordered>
      <Descriptions.Item label="User Request">
        <span className="node-detail-user-request">
          <span>{formatRunConsoleUserRequest(run?.feature_request)}</span>
          <Button
            aria-label="Copy full user request"
            className="node-detail-user-request-copy"
            disabled={!hasUserRequest}
            icon={<CopyOutlined />}
            onClick={copyFullUserRequest}
            size="small"
            title="Copy full user request"
            type="text"
          />
        </span>
      </Descriptions.Item>
      <Descriptions.Item label="Run Status">
        {run?.status ? <StatusTag value={run.status} /> : '—'}
      </Descriptions.Item>
      <Descriptions.Item label="Current Node">
        <span className="mono">{run?.current_node_id || '—'}</span>
      </Descriptions.Item>
      <Descriptions.Item label="Workflow">
        <span className="mono">{run?.flow_canonical_name || '—'}</span>
      </Descriptions.Item>
      <Descriptions.Item label="Target Branch">
        <span className="mono">{run?.target_branch || '—'}</span>
      </Descriptions.Item>
      <Descriptions.Item label="Work Branch">
        <span className="mono">{run?.work_branch || '—'}</span>
      </Descriptions.Item>
      <Descriptions.Item label="Started At">
        <span className="mono">{runStartedAtLabel}</span>
      </Descriptions.Item>
      <Descriptions.Item label="Elapsed">
        <RunElapsed
          startedAt={run?.started_at}
          finishedAt={run?.finished_at}
          active={isRunActive}
        />
      </Descriptions.Item>
      <Descriptions.Item label="Publish Mode">
        {run?.publish_mode ? <StatusTag value={run.publish_mode} /> : '—'}
      </Descriptions.Item>
      <Descriptions.Item label="ACP Process">
        {run?.acp_process_status ? <StatusTag value={run.acp_process_status} /> : '—'}
      </Descriptions.Item>
      <Descriptions.Item label="ACP Command">
        <span className="mono">{run?.acp_process_command || '—'}</span>
      </Descriptions.Item>
      <Descriptions.Item label="ACP PID">
        <span className="mono">{run?.acp_process_pid || '—'}</span>
      </Descriptions.Item>
      {run?.status === 'crashed' && (
        <Descriptions.Item label="Recovery">
          <Button type="primary" onClick={onRecoverRun} loading={recoverRunLoading}>
            Recover run
          </Button>
        </Descriptions.Item>
      )}
      {run?.error_code && (
        <Descriptions.Item label="Error Code">
          <span className="mono">{run.error_code}</span>
        </Descriptions.Item>
      )}
      {run?.error_message && (
        <Descriptions.Item label="Error Message">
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
  return (
    <Descriptions size="small" column={1} bordered>
      <Descriptions.Item label="Branch">
        <span className="mono">{String(takeoverPayload.takeover_branch || '—')}</span>
      </Descriptions.Item>
      <Descriptions.Item label="Base HEAD">
        <span className="mono">{String(takeoverPayload.takeover_base_head_sha || '—')}</span>
      </Descriptions.Item>
      <Descriptions.Item label="Started By">
        <span className="mono">{String(takeoverPayload.takeover_started_by || '—')}</span>
      </Descriptions.Item>
      <Descriptions.Item label="Started At">
        <span className="mono">{formatDateTime(takeoverPayload.takeover_started_at)}</span>
      </Descriptions.Item>
    </Descriptions>
  );
}
