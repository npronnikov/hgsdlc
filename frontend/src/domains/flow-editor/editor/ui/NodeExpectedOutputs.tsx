/**
 * NodeExpectedOutputs — state-less секция NodeEditPanel: generated artifacts
 * (produced_artifacts) + expected mutations (только когда есть).
 *
 * Все данные/хендлеры из `editor`. Никаких hooks.
 * Из NodeEditPanel.jsx (lines 504-619).
 */

import { Button, Input, Select, Typography } from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';

import type { UseFlowEditorResult } from '../hooks/useFlowEditor';

const { Title, Text } = Typography;

const SCOPE_OPTIONS = [
  { value: 'project', labelKey: 'flowEditor.scopeProject' },
  { value: 'run', labelKey: 'flowEditor.scopeRun' },
];
const SHOW_EXPECTED_CHANGES_EDITOR = false;

export interface NodeExpectedOutputsProps {
  editor: UseFlowEditorResult;
}

export function NodeExpectedOutputs({ editor }: NodeExpectedOutputsProps): JSX.Element | null {
  const { t } = useTranslation();
  const {
    selectedNode, selectedNodeKind,
    isReadOnly,
    updateSelectedNodeList, addSelectedNodeListItem, removeSelectedNodeListItem,
    flowMeta,
  } = editor;

  if (selectedNodeKind === 'terminal') {
    return null;
  }

  const data = (selectedNode?.data ?? {}) as Record<string, unknown>;
  const outputsAutoManaged = selectedNodeKind === 'human_input';
  const isOutputEditorReadOnly = isReadOnly || outputsAutoManaged;
  const expectedMutations = Array.isArray(data.expectedMutations)
    ? (data.expectedMutations as Array<Record<string, unknown>>)
    : [];
  const scopeOptions = SCOPE_OPTIONS.map((option) => ({ value: option.value, label: t(option.labelKey) }));
  const showExpectedChangesSection = SHOW_EXPECTED_CHANGES_EDITOR || expectedMutations.length > 0;
  const isExpectedChangesReadOnly = isReadOnly || !SHOW_EXPECTED_CHANGES_EDITOR;

  const projectPathPlaceholder = (scope: unknown): string => (
    flowMeta.multirepository && (scope || 'project') === 'project' ? 'alias:path' : 'path'
  );
  const projectPathTitle = (scope: unknown): string => (
    flowMeta.multirepository && (scope || 'project') === 'project'
      ? t('flowEditor.tipProjectPathMultirepo')
      : t('flowEditor.tipProjectPath')
  );

  return (
    <div className="flow-section">
      <Title level={5}>{t('flowEditor.titleExpectedOutputs')}</Title>
      <Text className="muted">{t('flowEditor.labelGeneratedArtifacts')}</Text>
      {outputsAutoManaged && (
        <Text type="secondary" style={{ display: 'block', marginTop: 4, marginBottom: 8 }}>
          {t('flowEditor.hintAutoManagedOutputs')}
        </Text>
      )}
      <div className="context-list">
        {(data.producedArtifacts as Array<Record<string, unknown>> || []).map((entry, index) => (
          <div key={`artifact-${index}`} className="context-row artifact-context-row">
            <div className="context-row-header">
              <Text className="muted">{t('flowEditor.labelArtifactN', { n: index + 1 })}</Text>
              <Button
                size="small"
                type="default"
                danger
                className="artifact-delete-btn"
                icon={<DeleteOutlined />}
                disabled={isOutputEditorReadOnly}
                onClick={() => removeSelectedNodeListItem('producedArtifacts', index)}
              />
            </div>
            <div className="context-row-fields artifact-row-fields">
              <Select
                value={(entry.scope as string) || 'run'}
                options={scopeOptions}
                disabled={isOutputEditorReadOnly}
                title={t('flowEditor.tipArtifactScope')}
                onChange={(value: string) => updateSelectedNodeList('producedArtifacts', index, { scope: value })}
              />
              <Input
                className="context-field-full artifact-path-input"
                value={(entry.path as string) || ''}
                placeholder={projectPathPlaceholder(entry.scope)}
                disabled={isOutputEditorReadOnly}
                title={projectPathTitle(entry.scope)}
                onChange={(event) =>
                  updateSelectedNodeList('producedArtifacts', index, { path: event.target.value })
                }
              />
            </div>
          </div>
        ))}
        {!outputsAutoManaged && (
          <Button
            type="default"
            icon={<PlusOutlined />}
            disabled={isOutputEditorReadOnly}
            onClick={() => addSelectedNodeListItem('producedArtifacts', {
              path: '',
              required: true,
              scope: 'run',
            })}
          >
            {t('flowEditor.btnAddArtifact')}
          </Button>
        )}
      </div>

      {showExpectedChangesSection && (
        <>
          <Title level={5} style={{ marginTop: 12 }}>{t('flowEditor.titleExpectedMutations')}</Title>
          <Text className="muted">{t('flowEditor.labelModifiedArtifacts')}</Text>
          <div className="context-list">
            {expectedMutations.map((entry, index) => (
              <div key={`mutation-${index}`} className="mutation-row">
                <Select
                  value={(entry.scope as string) || 'project'}
                  options={scopeOptions}
                  disabled={isExpectedChangesReadOnly}
                  title={t('flowEditor.tipMutationScope')}
                  onChange={(value: string) => updateSelectedNodeList('expectedMutations', index, { scope: value })}
                />
                <Input
                  value={(entry.path as string) || ''}
                  placeholder={projectPathPlaceholder(entry.scope)}
                  disabled={isExpectedChangesReadOnly}
                  title={projectPathTitle(entry.scope)}
                  onChange={(event) => updateSelectedNodeList('expectedMutations', index, { path: event.target.value })}
                />
                <Input
                  value={(entry.node_id as string) || ''}
                  placeholder={t('flowEditor.phNodeIdGlob')}
                  disabled={isExpectedChangesReadOnly}
                  title={t('flowEditor.tipMutationNode')}
                  onChange={(event) => updateSelectedNodeList('expectedMutations', index, { node_id: event.target.value })}
                />
                {SHOW_EXPECTED_CHANGES_EDITOR && (
                  <Button
                    size="small"
                    type="default"
                    danger
                    icon={<DeleteOutlined />}
                    disabled={isExpectedChangesReadOnly}
                    onClick={() => removeSelectedNodeListItem('expectedMutations', index)}
                  />
                )}
              </div>
            ))}
            {SHOW_EXPECTED_CHANGES_EDITOR && (
              <Button
                type="default"
                icon={<PlusOutlined />}
                disabled={isExpectedChangesReadOnly}
                onClick={() => addSelectedNodeListItem('expectedMutations', { path: '', required: true, scope: 'project', node_id: '' })}
              >
                {t('flowEditor.btnAddChange')}
              </Button>
            )}
          </div>
        </>
      )}
    </div>
  );
}
