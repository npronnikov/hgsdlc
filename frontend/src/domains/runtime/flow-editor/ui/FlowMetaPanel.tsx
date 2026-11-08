/**
 * Панель метаданных flow (левая колонка, collapse «Flow settings») + FlowVersionPanel
 * (collapse «Version settings»). Порт 1:1 из frontend/src/components/flow/FlowMetaPanel.jsx.
 *
 * State-less: все данные/хендлеры приходят через `editor` (возврат useFlowEditor).
 */

import { Button, Input, Select, Switch, Typography } from 'antd';
import { DeleteOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';

import type { UseFlowEditorResult } from '../hooks/useFlowEditor';

const { Text } = Typography;
const FLOW_DESCRIPTION_MAX_LENGTH = 1024;

const platformOptions = [
  { value: 'FRONT', labelKey: 'catalog.platformFrontend' },
  { value: 'BACK', labelKey: 'catalog.platformBackend' },
  { value: 'DATA', labelKey: 'catalog.platformData' },
];
const flowKindOptions = [
  { value: 'analysis', labelKey: 'flowEditor.flowKindAnalysis' },
  { value: 'code', labelKey: 'flowEditor.flowKindCode' },
  { value: 'delivery', labelKey: 'flowEditor.flowKindDelivery' },
  { value: 'full-cycle', labelKey: 'flowEditor.flowKindFullCycle' },
];
const riskLevelOptions = [
  { value: 'low', label: 'low' },
  { value: 'medium', label: 'medium' },
  { value: 'high', label: 'high' },
  { value: 'critical', label: 'critical' },
];
const scopeOptions = [
  { value: 'organization', labelKey: 'catalog.scopeOrganization' },
  { value: 'team', labelKey: 'catalog.scopeTeam' },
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
  const { t } = useTranslation();
  const {
    flowMeta, versionOptions,
    flowVersion, handleVersionSelect, isEditing, canDeleteDraft, deleteCurrentDraft,
  } = editor;

  if (!flowMeta.flowId) {
    return (
      <div className="flow-version-list-panel">
        <div className="flow-outline-count">{t('flowEditor.versionsCount', { count: 0 })}</div>
        <div className="flow-panel-empty">{t('flowEditor.emptySaveToCreateVersion')}</div>
      </div>
    );
  }

  return (
    <div className="flow-version-list-panel">
      <div className="flow-outline-count">
        {t('flowEditor.versionsCount', { count: versionOptions.length })}
      </div>
      {versionOptions.length === 0 ? (
        <div className="flow-panel-empty">{t('flowEditor.emptyNoVersions')}</div>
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
                  aria-label={t('flowEditor.ariaSelectVersion', { version: version.value })}
                  disabled={isEditing}
                  onClick={() => handleVersionSelect(version.value)}
                >
                  <span className={`flow-outline-kind version-${status || 'unknown'}`} />
                  <span className="flow-outline-copy">
                    <span className="flow-outline-title">{t('flowEditor.versionWord', { value: version.value })}</span>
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
                    title={t('flowEditor.deleteDraftVersion', { value: version.value })}
                    aria-label={t('flowEditor.deleteDraftVersion', { value: version.value })}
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
  const { t } = useTranslation();
  const {
    flowMeta, updateFlowMeta, handleFlowIdChange, handleScopeChange, handleStartNodeChange, handleFailureNodeChange,
    isReadOnly, isCreateMode, versionOptions, nodes,
  } = editor;
  const platformSelectOptions = platformOptions.map((option) => ({ value: option.value, label: t(option.labelKey) }));
  const flowKindSelectOptions = flowKindOptions.map((option) => ({ value: option.value, label: t(option.labelKey) }));
  const scopeSelectOptions = scopeOptions.map((option) => ({ value: option.value, label: t(option.labelKey) }));

  return (
    <div className="flow-meta-panel">
      <FlowMetaGroup title={t('flowEditor.groupIdentity')} description={t('flowEditor.descIdentity')}>
        <div>
          <Text className="muted">{requiredLabel(t('flowEditor.fieldCodingAgent'))}</Text>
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
              placeholder={t('flowEditor.phSelectCodingAgent')}
              title={t('flowEditor.tipCodingAgent')}
            />
          </div>
        </div>
        <div>
          <Text className="muted">{requiredLabel(t('flowEditor.fieldName'))}</Text>
          <div className="field-control">
            <Input
              value={flowMeta.title}
              disabled={isReadOnly}
              onChange={(event) => updateFlowMeta({ title: event.target.value })}
              title={t('flowEditor.tipFlowName')}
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
              title={t('flowEditor.tipFlowId')}
            />
          </div>
        </div>
        <div>
          <Text className="muted">{t('flowEditor.fieldDescription')}</Text>
          <div className="field-control">
            <Input.TextArea
              rows={3}
              value={flowMeta.description}
              disabled={isReadOnly}
              maxLength={FLOW_DESCRIPTION_MAX_LENGTH}
              onChange={(event) => updateFlowMeta({ description: event.target.value })}
              title={t('flowEditor.tipFlowDescription')}
            />
          </div>
        </div>
      </FlowMetaGroup>

      <FlowMetaGroup title={t('flowEditor.groupOwnership')} description={t('flowEditor.descOwnership')}>
        <div>
          <Text className="muted">{requiredLabel(t('flowEditor.fieldTeamCode'))}</Text>
          <div className="field-control">
            <Input
              value={flowMeta.teamCode}
              disabled={isReadOnly}
              onChange={(event) => updateFlowMeta({ teamCode: event.target.value })}
              title={t('flowEditor.tipTeamCode')}
            />
          </div>
        </div>
        <div>
          <Text className="muted">{requiredLabel(t('flowEditor.fieldScope'))}</Text>
          <div className="field-control">
            <Select
              value={flowMeta.scope || undefined}
              disabled={isReadOnly}
              onChange={handleScopeChange}
              options={scopeSelectOptions}
              placeholder={t('flowEditor.phSelectScope')}
            />
          </div>
        </div>
        <div>
          <Text className="muted">{requiredLabel(t('flowEditor.fieldPlatform'))}</Text>
          <div className="field-control">
            <Select
              value={flowMeta.platformCode || undefined}
              disabled={isReadOnly}
              onChange={(value: string) => updateFlowMeta({ platformCode: value })}
              options={platformSelectOptions}
              placeholder={t('flowEditor.phSelectPlatform')}
              title={t('flowEditor.tipPlatform')}
            />
          </div>
        </div>
        <div>
          <Text className="muted">{t('flowEditor.fieldTags')}</Text>
          <div className="field-control">
            <Select
              mode="tags"
              value={flowMeta.tags || []}
              disabled={isReadOnly}
              onChange={(value: string[]) => updateFlowMeta({ tags: value })}
              placeholder={t('flowEditor.phAddTags')}
              title={t('flowEditor.tipTags')}
            />
          </div>
        </div>
      </FlowMetaGroup>

      <FlowMetaGroup title={t('flowEditor.groupClassification')} description={t('flowEditor.descClassification')}>
        <div>
          <Text className="muted">{t('flowEditor.fieldFlowKind')}</Text>
          <div className="field-control">
            <Select
              value={flowMeta.flowKind || undefined}
              disabled={isReadOnly}
              onChange={(value: string) => updateFlowMeta({ flowKind: value })}
              options={flowKindSelectOptions}
              placeholder={t('flowEditor.phSelectFlowKind')}
              title={t('flowEditor.tipFlowKind')}
            />
          </div>
        </div>
        <div>
          <Text className="muted">{t('flowEditor.fieldRiskLevel')}</Text>
          <div className="field-control">
            <Select
              value={flowMeta.riskLevel || undefined}
              disabled={isReadOnly}
              onChange={(value: string) => updateFlowMeta({ riskLevel: value })}
              options={riskLevelOptions}
              placeholder={t('flowEditor.phSelectRiskLevel')}
              title={t('flowEditor.tipRiskLevel')}
            />
          </div>
        </div>
        {!isCreateMode && (
          <div>
            <Text className="muted">{t('flowEditor.fieldPublication')}</Text>
            <div className="mono">{flowMeta.publicationStatus || (flowMeta.status === 'published' ? 'published' : 'draft')}</div>
          </div>
        )}
      </FlowMetaGroup>

      <FlowMetaGroup title={t('flowEditor.groupRouting')} description={t('flowEditor.descRouting')}>
        <div>
          <Text className="muted">{requiredLabel(t('flowEditor.fieldStartNode'))}</Text>
          <div className="field-control">
            <Select
              value={flowMeta.startNodeId}
              disabled={isReadOnly}
              onChange={handleStartNodeChange}
              options={nodes.map((node) => ({ value: node.id, label: node.id }))}
              title={t('flowEditor.tipStartNode')}
            />
          </div>
        </div>
        <div>
          <Text className="muted">{requiredLabel(t('flowEditor.fieldFailureNode'))}</Text>
          <div className="field-control">
            <Select
              value={flowMeta.failureNodeId}
              disabled={isReadOnly}
              onChange={handleFailureNodeChange}
              options={nodes
                .filter((node) => (node.data?.nodeKind || node.data?.type) === 'terminal')
                .map((node) => ({ value: node.id, label: node.id }))}
              title={t('flowEditor.tipFailureNode')}
            />
          </div>
        </div>
      </FlowMetaGroup>

      <FlowMetaGroup title={t('flowEditor.groupGuards')} description={t('flowEditor.descGuards')}>
        <div className="switch-row">
          <Text className="muted">{t('flowEditor.fieldStopFlowOutputMissing')}</Text>
          <Switch
            aria-label={t('flowEditor.fieldStopFlowOutputMissing')}
            checked={flowMeta.failOnMissingDeclaredOutput}
            disabled={isReadOnly}
            onChange={(checked: boolean) => updateFlowMeta({ failOnMissingDeclaredOutput: checked })}
          />
        </div>
        <div className="switch-row">
          <Text className="muted">{t('flowEditor.fieldStopFlowMutationMissing')}</Text>
          <Switch
            aria-label={t('flowEditor.fieldStopFlowMutationMissing')}
            checked={flowMeta.failOnMissingExpectedMutation}
            disabled={isReadOnly}
            onChange={(checked: boolean) => updateFlowMeta({ failOnMissingExpectedMutation: checked })}
          />
        </div>
        <div className="switch-row">
          <Text className="muted">{t('flowEditor.fieldMultirepository')}</Text>
          <Switch
            aria-label={t('flowEditor.fieldMultirepository')}
            checked={!!flowMeta.multirepository}
            disabled={isReadOnly}
            onChange={(checked: boolean) => updateFlowMeta({ multirepository: checked })}
          />
        </div>
      </FlowMetaGroup>
    </div>
  );
}
