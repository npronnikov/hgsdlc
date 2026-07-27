/**
 * NodeEditPanel — тонкий композитор правой панели редактора flow (когда нода выбрана).
 *
 * Монтирует 6 state-less секций: NodeBasicFields, NodeExecutionContext,
 * NodeExpectedOutputs, NodeRetryPolicy, NodeTransitions, NodeLinkedResources.
 * Внутри 0 хуков — вся state живёт в `editor` (возврат useFlowEditor).
 *
 * Раньше — god-component 1058 строк (frontend/src/components/flow/NodeEditPanel.jsx).
 */

import type { UseFlowEditorResult } from '../hooks/useFlowEditor';
import { NodeBasicFields } from './NodeBasicFields';
import { NodeExecutionContext } from './NodeExecutionContext';
import { NodeExpectedOutputs } from './NodeExpectedOutputs';
import { NodeRetryPolicy } from './NodeRetryPolicy';
import { NodeTransitions } from './NodeTransitions';
import { NodeLinkedResources } from './NodeLinkedResources';

export interface NodeEditPanelProps {
  editor: UseFlowEditorResult;
}

export function NodeEditPanel({ editor }: NodeEditPanelProps): JSX.Element {
  return (
    <>
      <NodeBasicFields editor={editor} />
      <div className="flow-panel-card flow-panel-card-node-extra">
        <NodeExecutionContext editor={editor} />
        <NodeExpectedOutputs editor={editor} />
        <NodeRetryPolicy editor={editor} />
        <NodeTransitions editor={editor} />
        <NodeLinkedResources editor={editor} />
      </div>
    </>
  );
}
