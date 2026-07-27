/**
 * NodeEditPanel — инспектор выбранной ноды в правой колонке (flow-workspace-panel--inspector).
 *
 * Один Card.flow-panel-card: node-inspector-heading (title + id + type) + 4-табовый
 * Tabs (general/context/instruction/runtime) + .node-inspector-tab-content[data-active-tab],
 * который прямыми потомками рендерит секции с data-inspector-tab-section (CSS v1 прячет
 * неактивные вкладки). Секции скомпонованы из state-less под-компонентов:
 * NodeBasicFields (general/instruction/runtime), NodeExecutionContext + NodeExpectedOutputs
 * (context), NodeRetryPolicy + NodeTransitions (general), NodeLinkedResources (runtime).
 *
 * Порт frontend/src/components/flow/NodeEditPanel.jsx (1058 строк → тонкий композитор).
 */

import { useEffect, useState } from 'react';
import { Card, Tabs, Typography } from 'antd';

import type { UseFlowEditorResult } from '../hooks/useFlowEditor';
import { NodeBasicFields } from './NodeBasicFields';
import { NodeExecutionContext } from './NodeExecutionContext';
import { NodeExpectedOutputs } from './NodeExpectedOutputs';
import { NodeRetryPolicy } from './NodeRetryPolicy';
import { NodeTransitions } from './NodeTransitions';
import { NodeLinkedResources } from './NodeLinkedResources';

const { Title } = Typography;

const NODE_TYPE_LABELS: Record<string, string> = {
  ai: 'AI Executor',
  command: 'Shell Command',
  human_input: 'Human Input Gate',
  human_approval: 'Human Approval Gate',
  terminal: 'Stop Flow',
};

export interface NodeEditPanelProps {
  editor: UseFlowEditorResult;
}

export function NodeEditPanel({ editor }: NodeEditPanelProps): JSX.Element {
  const { selectedNode, selectedNodeKind } = editor;
  const [activeTab, setActiveTab] = useState<string>('general');

  useEffect(() => {
    setActiveTab('general');
  }, [selectedNode?.id]);

  const data = (selectedNode?.data ?? {}) as Record<string, unknown>;
  const selectedNodeTitle = (data.title as string) || selectedNode?.id || 'Selected node';
  const selectedNodeTypeLabel = NODE_TYPE_LABELS[selectedNodeKind] || selectedNodeKind || 'Node';

  return (
    <Card className="flow-panel-card">
      <div className="node-inspector-heading">
        <Title level={5}>{selectedNodeTitle}</Title>
        <div className="node-inspector-meta">
          <span className="mono">{selectedNode?.id}</span>
          <span>{selectedNodeTypeLabel}</span>
        </div>
      </div>
      <Tabs
        className="node-inspector-tabs"
        activeKey={activeTab}
        onChange={setActiveTab}
        items={[
          { key: 'general', label: 'General' },
          { key: 'context', label: 'Context' },
          { key: 'instruction', label: 'Instruction' },
          { key: 'runtime', label: 'Runtime' },
        ]}
      />
      <div
        className="form-stack node-inspector-tab-content"
        data-testid="node-inspector-tab-content"
        data-active-tab={activeTab}
        role="tabpanel"
        aria-label={`${activeTab[0]!.toUpperCase()}${activeTab.slice(1)} node settings`}
      >
        <NodeBasicFields editor={editor} />
        <div data-inspector-tab-section="context">
          <NodeExecutionContext editor={editor} />
        </div>
        <div data-inspector-tab-section="context">
          <NodeExpectedOutputs editor={editor} />
        </div>
        <div data-inspector-tab-section="general">
          <NodeRetryPolicy editor={editor} />
        </div>
        <div data-inspector-tab-section="general">
          <NodeTransitions editor={editor} />
        </div>
        <div data-inspector-tab-section="runtime">
          <NodeLinkedResources editor={editor} />
        </div>
      </div>
    </Card>
  );
}
