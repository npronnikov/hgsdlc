/**
 * NodeBasicFields — state-less секция NodeEditPanel: id/name/description/type +
 * approve/input role + AI Instruction/Model + Human gate Instruction + Bash commands.
 *
 * Рендерит «голые» section-div'ы с data-inspector-tab-section (general/instruction/runtime),
 * прямыми потомками .node-inspector-tab-content — CSS v1 скрывает неактивные вкладки.
 * Никаких hooks / Card / шапки — шапка живёт в NodeEditPanel (node-inspector-heading).
 *
 * Из NodeEditPanel.jsx (lines 187-502, частично).
 */

import { Input, Select, Typography } from 'antd';

import type { UseFlowEditorResult } from '../hooks/useFlowEditor';

const { Text } = Typography;

const ROLE_OPTIONS = [
  { value: 'ADMIN', label: 'Admin' },
  { value: 'FLOW_CONFIGURATOR', label: 'Flow Configurator' },
  { value: 'PRODUCT_OWNER', label: 'Product Owner' },
  { value: 'TEAM_MEMBER', label: 'Team Member' },
];

const requiredLabel = (label: string): string => `${label} *`;

export interface NodeBasicFieldsProps {
  editor: UseFlowEditorResult;
}

export function NodeBasicFields({ editor }: NodeBasicFieldsProps): JSX.Element {
  const {
    selectedNode, selectedNodeKind,
    nodeIdDraft, setNodeIdDraft, canEditNodeId,
    isReadOnly,
    updateSelectedNode, renameSelectedNodeId,
  } = editor;

  const data = (selectedNode?.data ?? {}) as Record<string, unknown>;

  return (
    <>
      <div data-inspector-tab-section="general">
        <Text className="muted">{requiredLabel('Node ID')}</Text>
        <div className="field-control">
          <Input
            value={nodeIdDraft}
            disabled={!canEditNodeId}
            title="Unique node identifier within the flow."
            onChange={(event) => {
              if (!canEditNodeId) {
                return;
              }
              setNodeIdDraft(event.target.value);
            }}
            onBlur={(event) => {
              if (!canEditNodeId) {
                return;
              }
              renameSelectedNodeId(event.target.value);
            }}
            onPressEnter={(event) => {
              if (!canEditNodeId) {
                return;
              }
              renameSelectedNodeId(event.currentTarget.value);
            }}
          />
        </div>
      </div>
      <div data-inspector-tab-section="general">
        <Text className="muted">{requiredLabel('Name')}</Text>
        <div className="field-control">
          <Input
            value={data.title as string}
            disabled={isReadOnly}
            title="Short display name of the node."
            onChange={(event) => updateSelectedNode({ title: event.target.value })}
          />
        </div>
      </div>
      <div data-inspector-tab-section="general">
        <Text className="muted">Description</Text>
        <div className="field-control">
          <Input.TextArea
            rows={2}
            value={data.description as string}
            disabled={isReadOnly}
            title="Description of the node purpose."
            onChange={(event) => updateSelectedNode({ description: event.target.value })}
          />
        </div>
      </div>
      <div data-inspector-tab-section="general">
        <Text className="muted">{requiredLabel('Node type')}</Text>
        <div className="field-control">
          <Select
            value={(data.nodeKind || data.type) as string}
            disabled
            title="Node type is set when node is created and cannot be changed."
            onChange={(value: string) => {
              updateSelectedNode({
                nodeKind: value,
                type: value,
                retryPolicy: value === 'ai' ? (((data.retryPolicy as { attempts?: number; onErrors?: string[] } | null) || null) as never) : null,
                skillRefs: value === 'ai' ? ((data.skillRefs as string[]) || []) : [],
                subagentRefs: value === 'ai' ? ((data.subagentRefs as string[]) || []) : [],
                mcpRefs: value === 'ai' ? ((data.mcpRefs as string[]) || []) : [],
                allowedRoles: value === 'human_input' || value === 'human_approval'
                  ? ((data.allowedRoles as string[]) || [])
                  : [],
                onSubmit: value === 'human_input' ? ((data.onSubmit as string) || '') : '',
                onApprove: value === 'human_approval' ? ((data.onApprove as string) || '') : '',
              });
            }}
            options={[
              { value: 'ai', label: 'AI Executor' },
              { value: 'command', label: 'Shell Command' },
              { value: 'human_input', label: 'Human Input Gate' },
              { value: 'human_approval', label: 'Human Approval Gate' },
              { value: 'terminal', label: 'Stop Flow' },
            ]}
          />
        </div>
      </div>
      {(selectedNodeKind === 'human_input' || selectedNodeKind === 'human_approval') && (
        <div data-inspector-tab-section="general">
          <Text className="muted">Approve/Input role</Text>
          <div className="field-control">
            <Select
              value={(data.allowedRoles as string[] | undefined)?.[0] || undefined}
              options={ROLE_OPTIONS}
              disabled={isReadOnly}
              allowClear
              placeholder="User role to pass gate"
              title="User role to pass gate"
              onChange={(value: string) => updateSelectedNode({ allowedRoles: value ? [value] : [] })}
            />
          </div>
          <Text type="secondary" style={{ marginTop: 4, display: 'block', fontSize: 12, textAlign: 'right' }}>Tech Approver by default</Text>
        </div>
      )}

      {selectedNodeKind === 'ai' && (
        <>
          <div className="node-inspector-instruction-field" data-inspector-tab-section="instruction">
            <Text className="muted">Instruction</Text>
            <div className="field-control">
              <Input.TextArea
                className="node-inspector-instruction-editor"
                rows={3}
                value={data.instruction as string}
                disabled={isReadOnly}
                title="Instruction for the AI node."
                onChange={(event) => updateSelectedNode({ instruction: event.target.value })}
              />
            </div>
          </div>
          <div data-inspector-tab-section="runtime">
            <Text className="muted">Model (optional)</Text>
            <div className="field-control">
              <Input
                value={(data.model as string) || ''}
                disabled={isReadOnly}
                placeholder="e.g. claude-opus-4-8 - sent through ACP"
                onChange={(event) => updateSelectedNode({ model: event.target.value || null })}
              />
            </div>
          </div>
        </>
      )}

      {(selectedNodeKind === 'human_input' || selectedNodeKind === 'human_approval') && (
        <div className="node-inspector-instruction-field" data-inspector-tab-section="instruction">
          <Text className="muted">Instruction for gate</Text>
          <div className="field-control">
            <Input.TextArea
              className="node-inspector-instruction-editor"
              rows={3}
              value={data.instruction as string}
              disabled={isReadOnly}
              title="Instruction text shown to the user at the human gate step."
              onChange={(event) => updateSelectedNode({ instruction: event.target.value })}
            />
          </div>
        </div>
      )}

      {selectedNodeKind === 'command' && (
        <div className="flow-section node-inspector-instruction-field" data-inspector-tab-section="instruction">
          <Text className="muted">Bash commands</Text>
          <div className="field-control">
            <Input.TextArea
              className="node-inspector-instruction-editor"
              rows={4}
              value={data.instruction as string}
              placeholder={'#!/usr/bin/env bash\nset -euo pipefail\necho "Hello"'}
              disabled={isReadOnly}
              title="Commands executed by the command node."
              onChange={(event) => updateSelectedNode({ instruction: event.target.value })}
            />
          </div>
        </div>
      )}

      {selectedNodeKind === 'terminal' && (
        <div className="flow-panel-empty" data-inspector-tab-section="instruction">
          This node type has no instruction.
        </div>
      )}
    </>
  );
}
