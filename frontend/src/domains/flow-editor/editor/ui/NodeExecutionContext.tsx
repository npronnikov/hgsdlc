/**
 * NodeExecutionContext — state-less секция NodeEditPanel: node input data
 * (execution_context entries: type/scope/transfer_mode/source_node/modifiable/path).
 *
 * Все данные/хендлеры из `editor`. Никаких hooks.
 * Из NodeEditPanel.jsx (lines 301-414).
 */

import { Button, Input, Select, Typography } from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';

import { EXECUTION_CONTEXT_TYPES } from '../../lib';
import {
  isExecutionContextSourceNodeRequired,
  shouldShowExecutionContextSourceNode,
} from '../../lib';
import type { UseFlowEditorResult } from '../hooks/useFlowEditor';

const { Title, Text } = Typography;

const SCOPE_OPTIONS = [
  { value: 'project', labelKey: 'flowEditor.scopeProject' },
  { value: 'run', labelKey: 'flowEditor.scopeRun' },
];
const TRANSFER_MODE_OPTIONS = [
  { value: 'by_ref', labelKey: 'flowEditor.transferByRef' },
  { value: 'by_value', labelKey: 'flowEditor.transferByValue' },
];
const MODIFIABLE_OPTIONS = [
  { value: 'no', labelKey: 'flowEditor.modifiableNo' },
  { value: 'yes', labelKey: 'flowEditor.modifiableYes' },
];

export interface NodeExecutionContextProps {
  editor: UseFlowEditorResult;
}

export function NodeExecutionContext({ editor }: NodeExecutionContextProps): JSX.Element | null {
  const { t } = useTranslation();
  const {
    selectedNode, selectedNodeKind, showExecutionContextEditor,
    isReadOnly, nodeIdOptions,
    updateSelectedNodeList, addSelectedNodeListItem, removeSelectedNodeListItem,
    flowMeta,
  } = editor;

  if (!showExecutionContextEditor) {
    return null;
  }

  const data = (selectedNode?.data ?? {}) as Record<string, unknown>;
  const executionContextAutoManaged = selectedNodeKind === 'human_input';
  const scopeOptions = SCOPE_OPTIONS.map((option) => ({ value: option.value, label: t(option.labelKey) }));
  const transferModeOptions = TRANSFER_MODE_OPTIONS.map((option) => ({ value: option.value, label: t(option.labelKey) }));
  const modifiableOptions = MODIFIABLE_OPTIONS.map((option) => ({ value: option.value, label: t(option.labelKey) }));
  const projectPathPlaceholder = (scope: unknown): string => (
    flowMeta.multirepository && (scope || 'project') === 'project' ? 'alias:path' : 'path'
  );
  const projectPathTitle = (scope: unknown): string => (
    flowMeta.multirepository && (scope || 'project') === 'project'
      ? t('flowEditor.tipProjectPathMultirepo')
      : t('flowEditor.tipProjectPath')
  );

  // Порт excludeHumanInputContextArtifact из NodeEditPanel.jsx: для auto-managed
  // (human_input) delete-кнопка не удаляет запись, а «исключает» её — ставит
  // {required:false, modifiable:false}. Исключённые записи ниже фильтруются из вида.
  const excludeHumanInputContextArtifact = (index: number): void => {
    updateSelectedNodeList('executionContext', index, { required: false, modifiable: false });
  };
  const rawContext = (data.executionContext as Array<Record<string, unknown>> | undefined) ?? [];
  const visibleExecutionContextEntries = rawContext
    .map((entry, index) => ({ entry, index }))
    .filter(({ entry }) => {
      if (!executionContextAutoManaged) {
        return true;
      }
      return entry?.modifiable === true || entry?.required === true;
    });

  return (
    <div className="flow-section">
      <Title level={5}>{t('flowEditor.titleExecutionContext')}</Title>
      <Text className="muted">{t('flowEditor.labelNodeInputData')}</Text>
      {executionContextAutoManaged && (
        <Text type="secondary" style={{ display: 'block', marginTop: 4, marginBottom: 8 }}>
          {t('flowEditor.hintAutoManagedContext')}
        </Text>
      )}
      <div className="context-list">
        {visibleExecutionContextEntries.map(({ entry, index }) => (
          <div key={`${entry.type}-${index}`} className="context-row">
            <div className="context-row-header">
              <Select
                value={entry.type as string}
                options={EXECUTION_CONTEXT_TYPES.map((item) => ({ value: item.value, label: t(item.labelKey) }))}
                disabled={isReadOnly || executionContextAutoManaged}
                title={t('flowEditor.tipContextType')}
                onChange={(value: string) => updateSelectedNodeList(
                  'executionContext',
                  index,
                  { type: value, scope: (entry.scope as string) || 'run', transfer_mode: (entry.transfer_mode as string) || 'by_ref' },
                )}
              />
              <Button
                size="small"
                type="default"
                danger
                className="artifact-delete-btn"
                icon={<DeleteOutlined />}
                disabled={isReadOnly}
                title={executionContextAutoManaged
                  ? t('flowEditor.tipExcludeArtifact')
                  : t('flowEditor.tipRemoveContextArtifact')}
                aria-label={executionContextAutoManaged
                  ? t('flowEditor.ariaExcludeArtifact')
                  : t('flowEditor.ariaRemoveContextArtifact')}
                onClick={() => {
                  if (executionContextAutoManaged) {
                    excludeHumanInputContextArtifact(index);
                    return;
                  }
                  removeSelectedNodeListItem('executionContext', index);
                }}
              />
            </div>
            {entry.type === 'artifact_ref' && (
              <div className="context-row-fields">
                <Select
                  value={(entry.scope as string) || 'run'}
                  options={scopeOptions}
                  disabled={isReadOnly || executionContextAutoManaged}
                  title={t('flowEditor.tipArtifactScope')}
                  onChange={(value: string) => updateSelectedNodeList('executionContext', index, {
                    scope: value,
                  })}
                />
                {selectedNodeKind === 'ai' && (
                  <Select
                    value={(entry.transfer_mode as string) || 'by_ref'}
                    options={transferModeOptions}
                    disabled={isReadOnly}
                    title={t('flowEditor.tipTransferMode')}
                    onChange={(value: string) => updateSelectedNodeList('executionContext', index, {
                      transfer_mode: value,
                    })}
                  />
                )}
                {shouldShowExecutionContextSourceNode(entry.scope as string) && (
                  <Select
                    value={(entry.node_id as string) || undefined}
                    options={nodeIdOptions.filter((opt) => opt.value !== selectedNode?.id)}
                    placeholder={isExecutionContextSourceNodeRequired(entry.scope as string)
                      ? t('flowEditor.phSourceNode')
                      : t('flowEditor.phSourceNodeOptional')}
                    disabled={isReadOnly || executionContextAutoManaged}
                    title={isExecutionContextSourceNodeRequired(entry.scope as string)
                      ? t('flowEditor.tipSourceNodeRequired')
                      : t('flowEditor.tipSourceNodeOptional')}
                    allowClear
                    popupClassName="node-source-select-dropdown"
                    popupMatchSelectWidth
                    getPopupContainer={(trigger) => trigger.parentElement || document.body}
                    onChange={(value: string) => updateSelectedNodeList('executionContext', index, { node_id: value || '' })}
                  />
                )}
                {selectedNodeKind === 'human_input' && (
                  <Select
                    value={entry.modifiable === true ? 'yes' : 'no'}
                    options={modifiableOptions}
                    disabled={isReadOnly}
                    title={t('flowEditor.tipModifiable')}
                    onChange={(value: string) => updateSelectedNodeList('executionContext', index, {
                      modifiable: value === 'yes',
                      required: value === 'yes' ? (entry.required !== false) : false,
                    })}
                  />
                )}
                <Input
                  className="context-field-full"
                  value={(entry.path as string) || ''}
                  placeholder={entry.scope === 'project' ? projectPathPlaceholder(entry.scope) : t('flowEditor.phFileName')}
                  disabled={isReadOnly || executionContextAutoManaged}
                  title={entry.scope === 'project' ? projectPathTitle(entry.scope) : t('flowEditor.tipPathInput')}
                  onChange={(event) => updateSelectedNodeList('executionContext', index, { path: event.target.value })}
                />
              </div>
            )}
          </div>
        ))}
        {!executionContextAutoManaged && (
          <Button
            type="default"
            icon={<PlusOutlined />}
            disabled={isReadOnly}
            onClick={() =>
              addSelectedNodeListItem('executionContext', {
                type: 'artifact_ref',
                required: true,
                scope: 'run',
                path: '',
                transfer_mode: 'by_ref',
              })
            }
          >
            {t('flowEditor.btnAddContext')}
          </Button>
        )}
      </div>
    </div>
  );
}
