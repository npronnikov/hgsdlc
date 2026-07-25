/**
 * ReviewSection — правая колонка страницы RunLaunch (flow preview + flow params summary).
 * Порт 1:1 из frontend/src/pages/RunLaunch.jsx:855-912 (run-launch-section-params + preview-card).
 *
 * R9 DOM-контракт: классы `run-launch-section-params`, `run-launch-param-section`,
 * `run-launch-param-header`, `flow-preview-list`, `run-launch-preview-card`,
 * `flow-launch-dialog`, `flow-preview-placeholder`, `flow-preview-canvas`, `flow-canvas`,
 * `card-muted` сохранены дословно.
 *
 * Машиная граница: LiveGraph импортируется из flow-editor/graph (LiveGraph —
 * flow-graph компонент, перенесён из runtime); остальные run-сайдбар компоненты
 * (NodeDetailPanel/AuditTab/...) — из runtime/run-detail.
 */

import { Card, Tag } from 'antd';
import { LiveGraph } from '@domains/flow-editor/graph';
import type { UseRunLaunchResult } from '../hooks';

interface ReviewSectionProps {
  vm: UseRunLaunchResult;
}

export function ReviewSection({ vm }: ReviewSectionProps): JSX.Element {
  const { launchConfig, selectedFlowId } = vm;
  return (
    <>
      <div className="run-launch-section run-launch-section-params">
        <div className="run-launch-section-title">Flow Parameters</div>
        <div className="run-launch-meta">
          <div className="run-launch-param-section">
            <div className="run-launch-param-header">
              <div>Expected skills</div>
              <Tag>{(launchConfig?.skills || []).length}</Tag>
            </div>
            <div className="mono flow-preview-list">
              {(launchConfig?.skills || []).length > 0
                ? launchConfig.skills.map((skill) => `> ${skill}`).join('\n')
                : '—'}
            </div>
          </div>
          <div className="run-launch-param-section">
            <div className="run-launch-param-header">
              <div>Expected subagents</div>
              <Tag>{(launchConfig?.subagents || []).length}</Tag>
            </div>
            <div className="mono flow-preview-list">
              {(launchConfig?.subagents || []).length > 0
                ? launchConfig.subagents.map((subagent) => `> ${subagent}`).join('\n')
                : '—'}
            </div>
          </div>
        </div>
      </div>
      <Card className="run-launch-preview-card">
        <div className="flow-launch-dialog">
          {launchConfig?.loading && <div className="card-muted">Loading configuration...</div>}
          {!launchConfig?.loading && !selectedFlowId && (
            <div className="flow-preview-placeholder card-muted">Select a Flow to launch.</div>
          )}
          {!launchConfig?.loading && selectedFlowId && !launchConfig?.flow && (
            <div className="flow-preview-placeholder card-muted">No Flows available for launch.</div>
          )}
          {!launchConfig?.loading &&
            selectedFlowId &&
            launchConfig?.flow &&
            !launchConfig?.flowSnapshot && (
              <div className="flow-preview-placeholder card-muted">
                Flow graph preview is unavailable.
              </div>
            )}
          {!launchConfig?.loading && launchConfig?.flowSnapshot && (
            <div className="flow-preview-canvas flow-canvas">
              <LiveGraph
                flowSnapshot={launchConfig.flowSnapshot as never}
                nodeExecutions={[]}
                activeNodeId={null}
                isActive={false}
                onNodeClick={undefined}
              />
            </div>
          )}
        </div>
      </Card>
    </>
  );
}
