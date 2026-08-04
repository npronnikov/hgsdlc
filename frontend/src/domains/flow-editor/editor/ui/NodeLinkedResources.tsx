/**
 * NodeLinkedResources — state-less секция NodeEditPanel: linked skills/subagents/MCP servers
 * (AI only). Select + List с описаниями.
 *
 * Все данные/хендлеры из `editor`. Никаких hooks.
 * Из NodeEditPanel.jsx (lines 977-1054).
 */

import { List, Select, Typography } from 'antd';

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

function renderMcpItemRow(ref: string, catalog: ReadonlyArray<CatalogItem>): JSX.Element {
  const server = catalog.find((entry) => entry.canonical === ref);
  return (
    <List.Item className="linked-item">
      <div className="linked-rule-row">
        <span className="mono linked-rule-name">{ref}</span>
        {server && server.enabled === false ? <Text type="secondary">disabled</Text> : null}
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
    return <div className="flow-panel-empty">No runtime settings for this node type.</div>;
  }

  const data = (selectedNode?.data ?? {}) as Record<string, unknown>;

  return (
    <>
      <div className="flow-section linked-block">
        <div className="linked-header">
          <Title level={5}>Linked skills</Title>
          <Text className="muted">AI only</Text>
        </div>
        <Select
          mode="multiple"
          options={skillOptions}
          value={(data.skillRefs as string[]) || []}
          disabled={isReadOnly}
          onChange={(value: string[]) => updateSelectedNode({ skillRefs: value })}
          placeholder="Select skills"
        />
        <List
          dataSource={(data.skillRefs as string[]) || []}
          locale={{ emptyText: 'No linked skills' }}
          renderItem={(ref: string) => renderItemRow(ref, skillsCatalog)}
        />
      </div>
      <div className="flow-section linked-block">
        <div className="linked-header">
          <Title level={5}>Linked subagents</Title>
          <Text className="muted">AI only</Text>
        </div>
        <Select
          mode="multiple"
          options={subagentOptions}
          value={(data.subagentRefs as string[]) || []}
          disabled={isReadOnly}
          onChange={(value: string[]) => updateSelectedNode({ subagentRefs: value })}
          placeholder="Select subagents"
        />
        <List
          dataSource={(data.subagentRefs as string[]) || []}
          locale={{ emptyText: 'No linked subagents' }}
          renderItem={(ref: string) => renderItemRow(ref, subagentsCatalog)}
        />
      </div>
      <div className="flow-section linked-block">
        <div className="linked-header">
          <Title level={5}>MCP refs</Title>
          <Text className="muted">AI only</Text>
        </div>
        <Select
          mode="tags"
          options={mcpServerOptions}
          value={(data.mcpRefs as string[]) || []}
          disabled={isReadOnly}
          onChange={(value: string[]) => updateSelectedNode({ mcpRefs: value })}
          placeholder="Select or enter MCP server names"
        />
        <List
          dataSource={(data.mcpRefs as string[]) || []}
          locale={{ emptyText: 'No MCP refs' }}
          renderItem={(ref: string) => renderMcpItemRow(ref, mcpServersCatalog)}
        />
      </div>
    </>
  );
}
