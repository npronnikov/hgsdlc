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
import { useTranslation } from 'react-i18next';

import type { UseFlowEditorResult } from '../hooks/useFlowEditor';

const { Text } = Typography;

const ROLE_OPTIONS = [
  { value: 'ADMIN', labelKey: 'flowEditor.roleAdmin' },
  { value: 'FLOW_CONFIGURATOR', labelKey: 'flowEditor.roleFlowConfigurator' },
  { value: 'PRODUCT_OWNER', labelKey: 'flowEditor.roleProductOwner' },
  { value: 'TEAM_MEMBER', labelKey: 'flowEditor.roleTeamMember' },
];

const requiredLabel = (label: string): string => `${label} *`;

export interface NodeBasicFieldsProps {
  editor: UseFlowEditorResult;
}

export function NodeBasicFields({ editor }: NodeBasicFieldsProps): JSX.Element {
  const { t } = useTranslation();
  const {
    selectedNode, selectedNodeKind,
    nodeIdDraft, setNodeIdDraft, canEditNodeId,
    isReadOnly,
    updateSelectedNode, renameSelectedNodeId,
  } = editor;

  const data = (selectedNode?.data ?? {}) as Record<string, unknown>;
  const roleOptions = ROLE_OPTIONS.map((option) => ({ value: option.value, label: t(option.labelKey) }));

  return (
    <>
      <div data-inspector-tab-section="general">
        <Text className="muted">{requiredLabel(t('flowEditor.fieldNodeId'))}</Text>
        <div className="field-control">
          <Input
            value={nodeIdDraft}
            disabled={!canEditNodeId}
            title={t('flowEditor.tipNodeId')}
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
        <Text className="muted">{requiredLabel(t('flowEditor.fieldName'))}</Text>
        <div className="field-control">
          <Input
            value={data.title as string}
            disabled={isReadOnly}
            title={t('flowEditor.tipNodeName')}
            onChange={(event) => updateSelectedNode({ title: event.target.value })}
          />
        </div>
      </div>
      <div data-inspector-tab-section="general">
        <Text className="muted">{t('flowEditor.fieldDescription')}</Text>
        <div className="field-control">
          <Input.TextArea
            rows={2}
            value={data.description as string}
            disabled={isReadOnly}
            title={t('flowEditor.tipNodeDescription')}
            onChange={(event) => updateSelectedNode({ description: event.target.value })}
          />
        </div>
      </div>
      <div data-inspector-tab-section="general">
        <Text className="muted">{requiredLabel(t('flowEditor.fieldNodeType'))}</Text>
        <div className="field-control">
          <Select
            value={(data.nodeKind || data.type) as string}
            disabled
            title={t('flowEditor.tipNodeType')}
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
              { value: 'ai', label: t('flowEditor.nodeTypeAi') },
              { value: 'command', label: t('flowEditor.nodeTypeCommand') },
              { value: 'human_input', label: t('flowEditor.nodeTypeHumanInput') },
              { value: 'human_approval', label: t('flowEditor.nodeTypeHumanApproval') },
              { value: 'terminal', label: t('flowEditor.nodeTypeTerminal') },
            ]}
          />
        </div>
      </div>
      {(selectedNodeKind === 'human_input' || selectedNodeKind === 'human_approval') && (
        <div data-inspector-tab-section="general">
          <Text className="muted">{t('flowEditor.fieldApproveInputRole')}</Text>
          <div className="field-control">
            <Select
              value={(data.allowedRoles as string[] | undefined)?.[0] || undefined}
              options={roleOptions}
              disabled={isReadOnly}
              allowClear
              placeholder={t('flowEditor.phUserRolePassGate')}
              title={t('flowEditor.tipUserRolePassGate')}
              onChange={(value: string) => updateSelectedNode({ allowedRoles: value ? [value] : [] })}
            />
          </div>
          <Text type="secondary" style={{ marginTop: 4, display: 'block', fontSize: 12, textAlign: 'right' }}>{t('flowEditor.techApproverDefault')}</Text>
        </div>
      )}

      {selectedNodeKind === 'ai' && (
        <>
          <div className="node-inspector-instruction-field" data-inspector-tab-section="instruction">
            <Text className="muted">{t('flowEditor.fieldInstruction')}</Text>
            <div className="field-control">
              <Input.TextArea
                className="node-inspector-instruction-editor instruction-textarea"
                rows={16}
                value={data.instruction as string}
                disabled={isReadOnly}
                title={t('flowEditor.tipAiInstruction')}
                onChange={(event) => updateSelectedNode({ instruction: event.target.value })}
              />
            </div>
          </div>
          <div data-inspector-tab-section="runtime">
            <Text className="muted">{t('flowEditor.fieldModelOptional')}</Text>
            <div className="field-control">
              <Input
                value={(data.model as string) || ''}
                disabled={isReadOnly}
                placeholder={t('flowEditor.phModelExample')}
                onChange={(event) => updateSelectedNode({ model: event.target.value || null })}
              />
            </div>
          </div>
        </>
      )}

      {(selectedNodeKind === 'human_input' || selectedNodeKind === 'human_approval') && (
        <div className="node-inspector-instruction-field" data-inspector-tab-section="instruction">
          <Text className="muted">{t('flowEditor.fieldInstructionForGate')}</Text>
          <div className="field-control">
            <Input.TextArea
              className="node-inspector-instruction-editor instruction-textarea"
              rows={4}
              value={data.instruction as string}
              disabled={isReadOnly}
              title={t('flowEditor.tipGateInstruction')}
              onChange={(event) => updateSelectedNode({ instruction: event.target.value })}
            />
          </div>
        </div>
      )}

      {selectedNodeKind === 'command' && (
        <div className="flow-section node-inspector-instruction-field" data-inspector-tab-section="instruction">
          <Text className="muted">{t('flowEditor.fieldBashCommands')}</Text>
          <div className="field-control">
            <Input.TextArea
              className="node-inspector-instruction-editor instruction-textarea"
              rows={4}
              value={data.instruction as string}
              placeholder={'#!/usr/bin/env bash\nset -euo pipefail\necho "Hello"'}
              disabled={isReadOnly}
              title={t('flowEditor.tipBashCommands')}
              onChange={(event) => updateSelectedNode({ instruction: event.target.value })}
            />
          </div>
        </div>
      )}

      {selectedNodeKind === 'terminal' && (
        <div className="flow-panel-empty" data-inspector-tab-section="instruction">
          {t('flowEditor.emptyTerminalNoInstruction')}
        </div>
      )}
    </>
  );
}
