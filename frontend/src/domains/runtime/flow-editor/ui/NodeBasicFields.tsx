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

import { Alert, Button, Checkbox, Input, Select, Typography } from 'antd';
import { useId } from 'react';
import { useTranslation } from 'react-i18next';
import { NODE_KIND_META } from '../../flow-graph';

import { useAuth } from '@shared/index';
import type { UseFlowEditorResult } from '../hooks/useFlowEditor';

const { Text } = Typography;

const requiredLabel = (label: string): string => `${label} *`;

export interface NodeBasicFieldsProps {
  editor: UseFlowEditorResult;
}

export function NodeBasicFields({ editor }: NodeBasicFieldsProps): JSX.Element {
  const { t } = useTranslation();
  const clarificationDescriptionId = useId();
  const {
    selectedNode, selectedNodeKind,
    nodeIdDraft, setNodeIdDraft, canEditNodeId,
    isReadOnly,
    updateSelectedNode, renameSelectedNodeId,
  } = editor;

  const data = (selectedNode?.data ?? {}) as Record<string, unknown>;
  const { roleCatalog, roleCatalogLoading, roleCatalogError, reloadRoleCatalog } = useAuth();
  const metadataUnavailable = !roleCatalog || roleCatalogLoading || Boolean(roleCatalogError);
  const optionsFor = (ids: string[] = []) => ids.map(id => ({ value: id, label: roleCatalog?.roles.find(role => role.id === id)?.label ?? id }));
  const normalized = editor.normalizedAssignments?.[selectedNode?.id ?? ''];
  const clarification = selectedNode?.data?.clarification;
  const defaultAssigneeRoles = roleCatalog?.defaults.approval_assignee_roles;
  const assignee = typeof data.assignee === 'string'
    ? (normalized?.assignee ?? data.assignee)
    : (data.assignee === undefined && !defaultAssigneeRoles ? roleCatalog?.defaults.approval_assignee : undefined);
  const reviewerExcludedRole = assignee ?? roleCatalog?.defaults.approval_assignee;
  const reviewers = Array.isArray(data.reviewers) && data.reviewers.every(role => typeof role === 'string')
    ? (normalized?.reviewers ?? data.reviewers as string[]) : undefined;
  const allowedRoles = Array.isArray(data.allowedRoles) && data.allowedRoles.every(role => typeof role === 'string')
    ? (normalized?.allowed_roles ?? data.allowedRoles as string[])
    : (data.allowedRoles === undefined ? roleCatalog?.defaults.human_input_roles : undefined);
  const invalidValue = (value: unknown, valid: boolean) => value !== undefined && !valid
    ? <Text type="danger">{JSON.stringify(value)}</Text> : null;


  return (
    <>
      {(selectedNodeKind === 'human_input' || selectedNodeKind === 'human_approval'
        || (selectedNodeKind === 'ai' && clarification?.enabled)) && metadataUnavailable && (
        <div data-inspector-tab-section="general">
          <Alert type={roleCatalogError ? 'error' : 'info'}
            message={roleCatalogError ?? t('flowEditor.loadingRoles', { defaultValue: 'Loading roles…' })}
            action={roleCatalogError ? <Button size="small" onClick={() => void reloadRoleCatalog()}>{t('common.retry', { defaultValue: 'Retry' })}</Button> : undefined} />
        </div>
      )}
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
                allowedRoles: value === 'human_input'
                  ? ((data.allowedRoles as string[]) || [])
                  : undefined,
                assignee: value === 'human_approval' ? data.assignee as string | undefined : undefined,
                reviewers: value === 'human_approval' ? data.reviewers as string[] | undefined : undefined,
                onSubmit: value === 'human_input' ? ((data.onSubmit as string) || '') : '',
                onApprove: value === 'human_approval' ? ((data.onApprove as string) || '') : '',
              });
            }}
            options={[
              { value: 'ai', label: NODE_KIND_META.ai!.label },
              { value: 'command', label: NODE_KIND_META.command!.label },
              { value: 'human_input', label: NODE_KIND_META.human_input!.label },
              { value: 'human_approval', label: NODE_KIND_META.human_approval!.label },
              { value: 'external_gate', label: NODE_KIND_META.external_gate!.label },
              { value: 'terminal', label: NODE_KIND_META.terminal!.label },
            ]}
          />
        </div>
      </div>
      {selectedNodeKind === 'human_input' && (
        <div data-inspector-tab-section="general">
          <Text className="muted">{t('flowEditor.fieldApproveInputRole')}</Text>
          <div className="field-control">
            <Select
              mode="multiple"
              value={allowedRoles}
              options={optionsFor(roleCatalog?.assignments.human_input_roles)}
              disabled={isReadOnly || metadataUnavailable}
              allowClear
              placeholder={t('flowEditor.phUserRolePassGate')}
              title={t('flowEditor.tipUserRolePassGate')}
              onChange={(allowedRoles: string[]) => updateSelectedNode({ allowedRoles })}
            />
          </div>
          {invalidValue(data.allowedRoles, Array.isArray(data.allowedRoles) && data.allowedRoles.every(role => typeof role === 'string'))}
        </div>
      )}

      {selectedNodeKind === 'human_approval' && (
        <>
          <div data-inspector-tab-section="general">
            <Text className="muted">{t('flowEditor.fieldAssigneeRole')}</Text>
            <div className="field-control">
              <Select
                value={assignee}
                options={optionsFor(roleCatalog?.assignments.approval_assignees)}
                disabled={isReadOnly || metadataUnavailable}
                allowClear
                placeholder={defaultAssigneeRoles && t('flowEditor.defaultAssigneeRoles', {
                  roles: optionsFor(defaultAssigneeRoles).map(option => option.label).join(', '),
                })}
                onChange={(assignee: string | undefined) => {
                  if (roleCatalog?.constraints.reviewers_exclude_assignee && Array.isArray(data.reviewers)) {
                    const nextReviewers = (reviewers ?? data.reviewers).filter(role => role !== (assignee ?? roleCatalog.defaults.approval_assignee));
                    updateSelectedNode({ assignee, reviewers: nextReviewers.length ? nextReviewers : undefined });
                  } else {
                    updateSelectedNode({ assignee });
                  }
                }}
              />
            </div>
            {invalidValue(data.assignee, typeof data.assignee === 'string')}
          </div>
          <div data-inspector-tab-section="general">
            <Text className="muted">{t('flowEditor.fieldReviewerRoles')}</Text>
            <div className="field-control">
              <Select
                mode="multiple"
                value={reviewers}
                options={optionsFor(roleCatalog?.assignments.approval_reviewers.filter(id => !roleCatalog.constraints.reviewers_exclude_assignee || id !== reviewerExcludedRole))}
                disabled={isReadOnly || metadataUnavailable}
                allowClear
                onChange={(reviewers: string[]) => updateSelectedNode({ reviewers: reviewers.length ? reviewers : undefined })}
              />
            </div>
            {invalidValue(data.reviewers, Array.isArray(data.reviewers) && data.reviewers.every(role => typeof role === 'string'))}
          </div>
        </>
      )}

      {selectedNodeKind === 'ai' && (
        <>
          <div data-inspector-tab-section="general">
            <Checkbox
              aria-describedby={clarificationDescriptionId}
              data-testid="flow-ai-clarification-enabled"
              checked={clarification?.enabled === true}
              disabled={isReadOnly}
              onChange={(event) => updateSelectedNode({
                clarification: { ...clarification, enabled: event.target.checked },
              })}
            >
              {t('clarification.allow')}
            </Checkbox>
            <Text id={clarificationDescriptionId} type="secondary" style={{ display: 'block', marginTop: 4 }}>
              {t('clarification.description')}
            </Text>
            {invalidValue(selectedNode?.data?.rawNode?.clarification, clarification !== undefined)}
          </div>
          {clarification?.enabled && (
            <div data-inspector-tab-section="general">
              <Text className="muted">{t('clarification.assignee')}</Text>
              <div className="field-control">
                <Select
                  aria-label={t('clarification.assignee')}
                  data-testid="flow-ai-clarification-assignee"
                  value={clarification.assignee === undefined ? undefined : normalized?.assignee ?? clarification.assignee}
                  options={optionsFor(roleCatalog?.assignments.team_roles)}
                  disabled={isReadOnly || metadataUnavailable}
                  allowClear
                  placeholder={t('clarification.defaultAssignee', {
                    roles: optionsFor(['TEAM_MEMBER', 'DEV', 'QA', 'SA']).map(option => option.label).join(', '),
                  })}
                  onChange={(assignee: string | undefined) => updateSelectedNode({
                    clarification: { enabled: true, ...(assignee === undefined ? {} : { assignee }) },
                  })}
                />
              </div>
            </div>
          )}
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
