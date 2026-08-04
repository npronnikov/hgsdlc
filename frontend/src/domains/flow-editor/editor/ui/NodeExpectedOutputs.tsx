/**
 * NodeExpectedOutputs — state-less секция NodeEditPanel: generated artifacts
 * (produced_artifacts) + expected mutations (только когда есть).
 *
 * Все данные/хендлеры из `editor`. Никаких hooks.
 * Из NodeEditPanel.jsx (lines 504-619).
 */

import { Button, Input, Select, Typography } from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';

import type { UseFlowEditorResult } from '../hooks/useFlowEditor';

const { Title, Text } = Typography;

const SCOPE_OPTIONS = [
  { value: 'project', label: 'Scope:project' },
  { value: 'run', label: 'Scope:run' },
];
const SHOW_EXPECTED_CHANGES_EDITOR = false;

export interface NodeExpectedOutputsProps {
  editor: UseFlowEditorResult;
}

export function NodeExpectedOutputs({ editor }: NodeExpectedOutputsProps): JSX.Element | null {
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
  const showExpectedChangesSection = SHOW_EXPECTED_CHANGES_EDITOR || expectedMutations.length > 0;
  const isExpectedChangesReadOnly = isReadOnly || !SHOW_EXPECTED_CHANGES_EDITOR;

  const projectPathPlaceholder = (scope: unknown): string => (
    flowMeta.multirepository && (scope || 'project') === 'project' ? 'alias:path' : 'path'
  );
  const projectPathTitle = (scope: unknown): string => (
    flowMeta.multirepository && (scope || 'project') === 'project'
      ? 'Project-scoped paths in multirepository flows must use alias:path.'
      : 'Path to the project artifact.'
  );

  return (
    <div className="flow-section">
      <Title level={5}>Expected outputs</Title>
      <Text className="muted">Generated artifacts</Text>
      {outputsAutoManaged && (
        <Text type="secondary" style={{ display: 'block', marginTop: 4, marginBottom: 8 }}>
          Auto-managed from execution_context entries with modifiable=true.
        </Text>
      )}
      <div className="context-list">
        {(data.producedArtifacts as Array<Record<string, unknown>> || []).map((entry, index) => (
          <div key={`artifact-${index}`} className="context-row artifact-context-row">
            <div className="context-row-header">
              <Text className="muted">Artifact #{index + 1}</Text>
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
                options={SCOPE_OPTIONS}
                disabled={isOutputEditorReadOnly}
                title="Scope where the artifact will be created."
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
            Add artifact
          </Button>
        )}
      </div>

      {showExpectedChangesSection && (
        <>
          <Title level={5} style={{ marginTop: 12 }}>Expected mutations</Title>
          <Text className="muted">Modified artifacts</Text>
          <div className="context-list">
            {expectedMutations.map((entry, index) => (
              <div key={`mutation-${index}`} className="mutation-row">
                <Select
                  value={(entry.scope as string) || 'project'}
                  options={SCOPE_OPTIONS}
                  disabled={isExpectedChangesReadOnly}
                  title="Scope where the expected change should happen."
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
                  placeholder="node_id (glob only)"
                  disabled={isExpectedChangesReadOnly}
                  title="Optional source node for DB-backed glob resolution."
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
                Add change
              </Button>
            )}
          </div>
        </>
      )}
    </div>
  );
}
