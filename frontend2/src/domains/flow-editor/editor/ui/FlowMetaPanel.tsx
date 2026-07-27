/**
 * Панель метаданных flow (левая колонка, collapse «Flow settings») + FlowVersionPanel
 * (collapse «Version settings»). Порт 1:1 из frontend/src/components/flow/FlowMetaPanel.jsx.
 *
 * State-less: все данные/хендлеры приходят через `editor` (возврат useFlowEditor).
 */

import { Button, Input, Select, Switch, Typography } from 'antd';
import { DeleteOutlined } from '@ant-design/icons';

import type { UseFlowEditorResult } from '../hooks/useFlowEditor';

const { Text } = Typography;

const platformOptions = [
  { value: 'FRONT', label: 'Frontend' },
  { value: 'BACK', label: 'Backend' },
  { value: 'DATA', label: 'Data' },
];
const flowKindOptions = [
  { value: 'analysis', label: 'Analysis' },
  { value: 'code', label: 'Code' },
  { value: 'delivery', label: 'Delivery' },
  { value: 'full-cycle', label: 'Full Cycle' },
];
const riskLevelOptions = [
  { value: 'low', label: 'low' },
  { value: 'medium', label: 'medium' },
  { value: 'high', label: 'high' },
  { value: 'critical', label: 'critical' },
];
const scopeOptions = [
  { value: 'organization', label: 'Organization' },
  { value: 'team', label: 'Team' },
];

const requiredLabel = (label: string): string => `${label} *`;
const formatVersionScope = (scope: string | undefined): string => (scope === 'team' ? 'team' : 'org');
const formatVersionStatus = (version: { publicationStatus?: string; status?: string }): string => String(version.publicationStatus || version.status || 'unknown')
  .replaceAll('_', ' ')
  .toLowerCase();

interface FlowMetaGroupProps {
  title: string;
  description: string;
  children: React.ReactNode;
}

function FlowMetaGroup({ title, description, children }: FlowMetaGroupProps): JSX.Element {
  return (
    <section className="flow-meta-group" role="group" aria-label={title}>
      <div className="flow-meta-group-heading">
        <Text strong>{title}</Text>
        <Text className="flow-meta-group-description">{description}</Text>
      </div>
      <div className="form-stack">{children}</div>
    </section>
  );
}

export interface FlowEditorPanelProps {
  editor: UseFlowEditorResult;
}

export function FlowVersionPanel({ editor }: FlowEditorPanelProps): JSX.Element {
  const {
    flowMeta, versionOptions,
    flowVersion, handleVersionSelect, isEditing, canDeleteDraft, deleteCurrentDraft,
  } = editor;

  if (!flowMeta.flowId) {
    return (
      <div className="flow-version-list-panel">
        <div className="flow-outline-count">0 versions</div>
        <div className="flow-panel-empty">Save the flow to create a version.</div>
      </div>
    );
  }

  return (
    <div className="flow-version-list-panel">
      <div className="flow-outline-count">
        {versionOptions.length} {versionOptions.length === 1 ? 'version' : 'versions'}
      </div>
      {versionOptions.length === 0 ? (
        <div className="flow-panel-empty">No versions for this flow.</div>
      ) : (
        <div className="flow-outline-list">
          {versionOptions.map((version) => {
            const active = version.value === flowVersion;
            const status = String(version.status || '').toLowerCase();
            const scopeLabel = formatVersionScope(version.scope);
            const statusLabel = formatVersionStatus(version);
            const canDeleteVersion = active && status === 'draft' && canDeleteDraft && !isEditing;
            return (
              <div
                key={version.value}
                className={`flow-outline-item flow-version-item${active ? ' is-active' : ''}${isEditing ? ' is-disabled' : ''}`}
                aria-current={active ? 'true' : undefined}
              >
                <button
                  type="button"
                  className="flow-version-select-btn"
                  aria-label={`Select version ${version.value}`}
                  disabled={isEditing}
                  onClick={() => handleVersionSelect(version.value)}
                >
                  <span className={`flow-outline-kind version-${status || 'unknown'}`} />
                  <span className="flow-outline-copy">
                    <span className="flow-outline-title">version {version.value}</span>
                    <span className="flow-outline-id mono">{scopeLabel} &middot; {statusLabel}</span>
                  </span>
                </button>
                {canDeleteVersion && (
                  <Button
                    danger
                    type="text"
                    size="small"
                    className="flow-version-delete-btn"
                    icon={<DeleteOutlined />}
                    title={`Delete draft v${version.value}`}
                    aria-label={`Delete draft v${version.value}`}
                    onClick={deleteCurrentDraft}
                  />
                )}
              </div>
            );
          })}
        </div>
      )}
    </div>
  );
}

export function FlowMetaPanel({ editor }: FlowEditorPanelProps): JSX.Element {
  const {
    flowMeta, updateFlowMeta, handleFlowIdChange, handleScopeChange, handleStartNodeChange, handleFailureNodeChange,
    isReadOnly, isCreateMode, versionOptions, nodes,
  } = editor;

  return (
    <div className="flow-meta-panel">
      <FlowMetaGroup title="Identity" description="Name and stable catalog identity">
        <div>
          <Text className="muted">{requiredLabel('Coding agent')}</Text>
          <div className="field-control">
            <Select
              value={flowMeta.codingAgent}
              disabled={isReadOnly}
              onChange={(value: string) => updateFlowMeta({ codingAgent: value })}
              options={[
                { value: 'qwen', label: 'qwen' },
                { value: 'gigacode', label: 'gigacode' },
                { value: 'claude', label: 'claude' },
                { value: 'codex', label: 'codex' },
                { value: 'opencode', label: 'opencode' },
              ]}
              placeholder="Select coding agent"
              title="Which coding agent this flow is executed with."
            />
          </div>
        </div>
        <div>
          <Text className="muted">{requiredLabel('Name')}</Text>
          <div className="field-control">
            <Input
              value={flowMeta.title}
              disabled={isReadOnly}
              onChange={(event) => updateFlowMeta({ title: event.target.value })}
              title="Short display name of the flow."
            />
          </div>
        </div>
        <div>
          <Text className="muted">{requiredLabel('Flow ID')}</Text>
          <div className="field-control">
            <Input
              aria-label="Flow ID"
              value={flowMeta.flowId}
              disabled={isReadOnly || !isCreateMode || versionOptions.length > 0}
              onChange={(event) => handleFlowIdChange(event.target.value)}
              title="Stable flow identifier used for canonical_name and references."
            />
          </div>
        </div>
        <div>
          <Text className="muted">Description</Text>
          <div className="field-control">
            <Input.TextArea
              rows={3}
              value={flowMeta.description}
              disabled={isReadOnly}
              onChange={(event) => updateFlowMeta({ description: event.target.value })}
              title="Short description of the flow scenario and purpose."
            />
          </div>
        </div>
      </FlowMetaGroup>

      <FlowMetaGroup title="Ownership" description="Ownership and reuse boundary">
        <div>
          <Text className="muted">{requiredLabel('Team code')}</Text>
          <div className="field-control">
            <Input
              value={flowMeta.teamCode}
              disabled={isReadOnly}
              onChange={(event) => updateFlowMeta({ teamCode: event.target.value })}
              title="Owner team code for this flow."
            />
          </div>
        </div>
        <div>
          <Text className="muted">{requiredLabel('Scope')}</Text>
          <div className="field-control">
            <Select
              value={flowMeta.scope || undefined}
              disabled={isReadOnly}
              onChange={handleScopeChange}
              options={scopeOptions}
              placeholder="Select scope"
            />
          </div>
        </div>
        <div>
          <Text className="muted">{requiredLabel('Platform')}</Text>
          <div className="field-control">
            <Select
              value={flowMeta.platformCode || undefined}
              disabled={isReadOnly}
              onChange={(value: string) => updateFlowMeta({ platformCode: value })}
              options={platformOptions}
              placeholder="Select platform"
              title="Flow target platform: FRONT, BACK, or DATA."
            />
          </div>
        </div>
        <div>
          <Text className="muted">Tags</Text>
          <div className="field-control">
            <Select
              mode="tags"
              value={flowMeta.tags || []}
              disabled={isReadOnly}
              onChange={(value: string[]) => updateFlowMeta({ tags: value })}
              placeholder="Add tags"
              title="Tags used to filter and search flows."
            />
          </div>
        </div>
      </FlowMetaGroup>

      <FlowMetaGroup title="Classification" description="Search and risk context">
        <div>
          <Text className="muted">Flow kind</Text>
          <div className="field-control">
            <Select
              value={flowMeta.flowKind || undefined}
              disabled={isReadOnly}
              onChange={(value: string) => updateFlowMeta({ flowKind: value })}
              options={flowKindOptions}
              placeholder="Select flow kind"
              title="Flow type: analysis, code, delivery, or full-cycle."
            />
          </div>
        </div>
        <div>
          <Text className="muted">Risk level</Text>
          <div className="field-control">
            <Select
              value={flowMeta.riskLevel || undefined}
              disabled={isReadOnly}
              onChange={(value: string) => updateFlowMeta({ riskLevel: value })}
              options={riskLevelOptions}
              placeholder="Select risk level"
              title="Execution risk level for this flow."
            />
          </div>
        </div>
        {!isCreateMode && (
          <div>
            <Text className="muted">Publication</Text>
            <div className="mono">{flowMeta.publicationStatus || (flowMeta.status === 'published' ? 'published' : 'draft')}</div>
          </div>
        )}
      </FlowMetaGroup>

      <FlowMetaGroup title="Routing" description="Entry and failure paths">
        <div>
          <Text className="muted">{requiredLabel('Start node')}</Text>
          <div className="field-control">
            <Select
              value={flowMeta.startNodeId}
              disabled={isReadOnly}
              onChange={handleStartNodeChange}
              options={nodes.map((node) => ({ value: node.id, label: node.id }))}
              title="Node where flow execution starts."
            />
          </div>
        </div>
        <div>
          <Text className="muted">{requiredLabel('Failure node')}</Text>
          <div className="field-control">
            <Select
              value={flowMeta.failureNodeId}
              disabled={isReadOnly}
              onChange={handleFailureNodeChange}
              options={nodes
                .filter((node) => (node.data?.nodeKind || node.data?.type) === 'terminal')
                .map((node) => ({ value: node.id, label: node.id }))}
              title="Terminal node used for implicit failure transitions after unrecoverable run errors."
            />
          </div>
        </div>
      </FlowMetaGroup>

      <FlowMetaGroup title="Guards" description="Runtime integrity checks">
        <div className="switch-row">
          <Text className="muted">Stop Flow if expected output is missing</Text>
          <Switch
            aria-label="Stop Flow if expected output is missing"
            checked={flowMeta.failOnMissingDeclaredOutput}
            disabled={isReadOnly}
            onChange={(checked: boolean) => updateFlowMeta({ failOnMissingDeclaredOutput: checked })}
          />
        </div>
        <div className="switch-row">
          <Text className="muted">Stop Flow if expected mutation is missing</Text>
          <Switch
            aria-label="Stop Flow if expected mutation is missing"
            checked={flowMeta.failOnMissingExpectedMutation}
            disabled={isReadOnly}
            onChange={(checked: boolean) => updateFlowMeta({ failOnMissingExpectedMutation: checked })}
          />
        </div>
        <div className="switch-row">
          <Text className="muted">Multirepository flow</Text>
          <Switch
            aria-label="Multirepository flow"
            checked={!!flowMeta.multirepository}
            disabled={isReadOnly}
            onChange={(checked: boolean) => updateFlowMeta({ multirepository: checked })}
          />
        </div>
      </FlowMetaGroup>
    </div>
  );
}
