/**
 * useFlowDebuggerNodeSelection — чистая производная выбора узла в flow-debugger:
 * latest node-exec по node_id, выбранный exec и выбранный узел (из flow-snapshot).
 *
 * Вынесено из useFlowDebugger (05-decision §2.1/R1). Чистые мемо; поведение 1:1.
 */
import { useMemo } from 'react';
import type {
  PolledNodeExecutionLike as NodeExecutionLike,
  PolledRunLike as RunLike,
} from '@domains/runtime/run-detail';

export interface FlowDebuggerNodeSelectionInput {
  nodeExecutions: NodeExecutionLike[];
  run: RunLike | null;
  selectedNodeId: string | null;
  selectedNodeExecutionId: string | null;
}

export interface FlowDebuggerNodeSelectionResult {
  latestNodeExecByNodeId: Record<string, Record<string, unknown>>;
  selectedNodeExec: Record<string, unknown> | null;
  selectedNode: Record<string, unknown> | null;
}

export function useFlowDebuggerNodeSelection(
  input: FlowDebuggerNodeSelectionInput,
): FlowDebuggerNodeSelectionResult {
  const { nodeExecutions, run, selectedNodeId, selectedNodeExecutionId } = input;

  // Latest node-exec per node_id, plus selected node/exec resolution.
  const latestNodeExecByNodeId = useMemo(() => {
    const map: Record<string, Record<string, unknown>> = {};
    for (const exec of nodeExecutions) {
      const execRec = exec as Record<string, unknown>;
      const prev = map[String(execRec.node_id)];
      if (!prev || new Date(String(execRec.started_at)) > new Date(String(prev.started_at))) {
        map[String(execRec.node_id)] = execRec;
      }
    }
    return map;
  }, [nodeExecutions]);

  const selectedNodeExec = useMemo<Record<string, unknown> | null>(() => {
    if (selectedNodeExecutionId) {
      const byId = (nodeExecutions as Array<Record<string, unknown>>).find(
        (exec) => exec.node_execution_id === selectedNodeExecutionId,
      );
      if (byId) return byId;
    }
    if (selectedNodeId) return latestNodeExecByNodeId[selectedNodeId] || null;
    return null;
  }, [latestNodeExecByNodeId, nodeExecutions, selectedNodeExecutionId, selectedNodeId]);

  const selectedNode = useMemo<Record<string, unknown> | null>(() => {
    if (!selectedNodeId) {
      return null;
    }
    const snapshot = (run as { flow_snapshot?: { nodes?: Array<Record<string, unknown>> } } | null)?.flow_snapshot?.nodes || [];
    const snapshotNode = snapshot.find((node) => node.id === selectedNodeId);
    if (!snapshotNode) {
      return {
        id: selectedNodeId,
        data: { nodeKind: (selectedNodeExec as { node_kind?: string } | null)?.node_kind || '' },
      };
    }
    return {
      id: snapshotNode.id,
      data: {
        title: snapshotNode.title || snapshotNode.id,
        instruction: snapshotNode.instruction || '',
        executionContext: snapshotNode.execution_context || snapshotNode.executionContext || [],
        producedArtifacts: snapshotNode.produced_artifacts || snapshotNode.producedArtifacts || [],
        skillRefs: snapshotNode.skill_refs || snapshotNode.skillRefs || [],
        subagentRefs: snapshotNode.subagent_refs || snapshotNode.subagentRefs || [],
        model: snapshotNode.model || '',
        nodeKind: snapshotNode.node_kind || snapshotNode.nodeKind || snapshotNode.type || (selectedNodeExec as { node_kind?: string } | null)?.node_kind || '',
      },
    };
  }, [run, selectedNodeExec, selectedNodeId]);

  return { latestNodeExecByNodeId, selectedNodeExec, selectedNode };
}
