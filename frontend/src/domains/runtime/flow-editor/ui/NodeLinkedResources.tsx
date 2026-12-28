/**
 * NodeLinkedResources — state-less секция NodeEditPanel: linked skills/subagents/MCP servers
 * (AI only). Select + List с описаниями.
 *
 * Все данные/хендлеры из `editor`. Никаких hooks.
 * Из NodeEditPanel.jsx (lines 977-1054).
 */

import { List, Select, Typography } from 'antd';
import { useTranslation } from 'react-i18next';

import type { UseFlowEditorResult } from '../hooks/useFlowEditor';
import { isClearedResourceRef } from '../../lib/flowSerializer';
import type { CatalogItem } from '../../lib/types';

const { Title, Text } = Typography;

export interface NodeLinkedResourcesProps {
  editor: UseFlowEditorResult;
}

function renderItemRow(ref: string, catalog: ReadonlyArray<CatalogItem>): JSX.Element {
  const item = catalog.find((entry) => entry.canonical === ref);
  const description = item?.description || '';
  const snippet = description.length > 80
    ? `${description.slice(0, 80)}...`
    : description;
  return (
    <List.Item className="linked-item">
      <div className="linked-rule-row">
        <span className="mono linked-rule-name">{ref}</span>
      </div>
      {snippet && (
        <Text type="secondary" className="linked-rule-description">
          {snippet}
        </Text>
      )}
    </List.Item>
  );
}

function getResourceRefs(value: unknown) {
  if (!Array.isArray(value)) return { refs: [], invalid: value != null };
  const items = value.filter(ref => !isClearedResourceRef(ref));
  const refs = items.filter((ref): ref is string => typeof ref === 'string');
  // Select replaces the whole list, so editing a partial view would discard invalid YAML.
  return { refs, invalid: items.length !== refs.length };
}

export function NodeLinkedResources({ editor }: NodeLinkedResourcesProps): JSX.Element | null {
  const { t } = useTranslation();
  const {
    selectedNode, selectedNodeKind,
    isReadOnly,
    skillOptions,
    subagentOptions,
    mcpServerOptions,
    skillsCatalog,
    subagentsCatalog,
    mcpServersCatalog,
    updateSelectedNode,
  } = editor;

  if (selectedNodeKind !== 'ai') {
    return <div className="flow-panel-empty">{t('flowEditor.emptyNoRuntimeSettings')}</div>;
  }

  const data = (selectedNode?.data ?? {}) as Record<string, unknown>;
  const skills = getResourceRefs(data.skillRefs);
  const subagents = getResourceRefs(data.subagentRefs);
  const mcp = getResourceRefs(data.mcpRefs);

  return (
    <>
      <div className="flow-section linked-block">
        <div className="linked-header">
          <Title level={5}>{t('flowEditor.titleLinkedSkills')}</Title>
          <Text className="muted">{t('flowEditor.labelAiOnly')}</Text>
        </div>
        <Select
          mode="multiple"
          options={skillOptions}
          value={skills.refs}
          disabled={isReadOnly || skills.invalid}
          onChange={(value: string[]) => updateSelectedNode({ skillRefs: value })}
          placeholder={t('flowEditor.phSelectSkills')}
        />
        {skills.invalid && <Text type="warning">{t('flowEditor.invalidResourceRefs')}</Text>}
        <List
          dataSource={skills.refs}
          locale={{ emptyText: t('flowEditor.emptyNoLinkedSkills') }}
          renderItem={(ref: string) => renderItemRow(ref, skillsCatalog)}
        />
      </div>
      <div className="flow-section linked-block">
        <div className="linked-header">
          <Title level={5}>{t('flowEditor.titleLinkedSubagents')}</Title>
          <Text className="muted">{t('flowEditor.labelAiOnly')}</Text>
        </div>
        <Select
          mode="multiple"
          options={subagentOptions}
          value={subagents.refs}
          disabled={isReadOnly || subagents.invalid}
          onChange={(value: string[]) => updateSelectedNode({ subagentRefs: value })}
          placeholder={t('flowEditor.phSelectSubagents')}
        />
        {subagents.invalid && <Text type="warning">{t('flowEditor.invalidResourceRefs')}</Text>}
        <List
          dataSource={subagents.refs}
          locale={{ emptyText: t('flowEditor.emptyNoLinkedSubagents') }}
          renderItem={(ref: string) => renderItemRow(ref, subagentsCatalog)}
        />
      </div>
      <div className="flow-section linked-block">
        <div className="linked-header">
          <Title level={5}>{t('flowEditor.titleMcpRefs')}</Title>
          <Text className="muted">{t('flowEditor.labelAiOnly')}</Text>
        </div>
        <Select
          mode="tags"
          showSearch
          optionFilterProp="label"
          options={mcpServerOptions}
          value={mcp.refs}
          disabled={isReadOnly || mcp.invalid}
          onChange={(value: string[]) => updateSelectedNode({ mcpRefs: value })}
          placeholder={t('flowEditor.phSelectMcp')}
        />
        {mcp.invalid && <Text type="warning">{t('flowEditor.invalidResourceRefs')}</Text>}
        <List
          dataSource={mcp.refs}
          locale={{ emptyText: t('flowEditor.emptyNoMcpRefs') }}
          renderItem={(ref: string) => renderItemRow(ref, mcpServersCatalog)}
        />
      </div>
    </>
  );
}
