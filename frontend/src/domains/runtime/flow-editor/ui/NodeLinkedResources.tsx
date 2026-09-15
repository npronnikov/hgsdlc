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

function renderMcpItemRow(ref: string, catalog: ReadonlyArray<CatalogItem>, disabledLabel: string): JSX.Element {
  const server = catalog.find((entry) => entry.canonical === ref);
  return (
    <List.Item className="linked-item">
      <div className="linked-rule-row">
        <span className="mono linked-rule-name">{ref}</span>
        {server && server.enabled === false ? <Text type="secondary">{disabledLabel}</Text> : null}
      </div>
      {server?.description && (
        <Text type="secondary" className="linked-rule-description">
          {server.description}
        </Text>
      )}
    </List.Item>
  );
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
          value={(data.skillRefs as string[]) || []}
          disabled={isReadOnly}
          onChange={(value: string[]) => updateSelectedNode({ skillRefs: value })}
          placeholder={t('flowEditor.phSelectSkills')}
        />
        <List
          dataSource={(data.skillRefs as string[]) || []}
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
          value={(data.subagentRefs as string[]) || []}
          disabled={isReadOnly}
          onChange={(value: string[]) => updateSelectedNode({ subagentRefs: value })}
          placeholder={t('flowEditor.phSelectSubagents')}
        />
        <List
          dataSource={(data.subagentRefs as string[]) || []}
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
          mode="multiple"
          showSearch
          optionFilterProp="label"
          options={mcpServerOptions}
          value={(data.mcpRefs as string[]) || []}
          disabled={isReadOnly}
          onChange={(value: string[]) => updateSelectedNode({ mcpRefs: value })}
          placeholder={t('flowEditor.phSelectMcp')}
        />
        <List
          dataSource={(data.mcpRefs as string[]) || []}
          locale={{ emptyText: t('flowEditor.emptyNoMcpRefs') }}
          renderItem={(ref: string) => renderMcpItemRow(ref, mcpServersCatalog, t('flowEditor.mcpDisabled'))}
        />
      </div>
    </>
  );
}
