// Cross-domain snapshot store for the Flow Editor's LIVE (unsaved) state.
//
// The Flow Editor (feature: runtime/flow-editor) WRITES into this module; the assistant
// READS it at send-time when the user is on the FLOW_EDITOR screen. This keeps
// the coupling one-directional: the editor reaches into the assistant's barrel
// (`@domains/assistant`) to publish its snapshot, while the assistant never
// imports editor internals (which would violate the cross-domain boundary in
// eslint.config.js). Pure module-level state — no React, no api — so it lives in
// the model layer and both domains can import it.

import type { ChatChange, DerivedPageContext } from './pageContext';

/**
 * Live editor snapshot published by the Flow Editor. `currentYaml` is the
 * serialized graph the user is currently editing (may be unsaved / invalid).
 */
export interface FlowEditorLiveSnapshot {
  flowId: string | null;
  currentYaml: string;
  selectedNodeId: string | null;
  validationErrors: string[];
}

const EMPTY: FlowEditorLiveSnapshot = {
  flowId: null,
  currentYaml: '',
  selectedNodeId: null,
  validationErrors: [],
};

let snapshot: FlowEditorLiveSnapshot = EMPTY;

/** Publish the current editor state. Called by the Flow Editor on every change. */
export function setFlowEditorLiveState(next: FlowEditorLiveSnapshot | null): void {
  snapshot = next ?? EMPTY;
}

/** Clear the published snapshot. Called by the Flow Editor on unmount. */
export function resetFlowEditorLiveState(): void {
  snapshot = EMPTY;
}

/** Read the current snapshot (EMPTY when the Flow Editor is unmounted). */
export function getFlowEditorLiveState(): FlowEditorLiveSnapshot {
  return snapshot;
}

/**
 * Build the `changes` payload for the assistant chat request from the live
 * snapshot. Returns [] when there is nothing live to send (no editor mounted,
 * or an empty editor).
 */
export function buildFlowEditorChanges(page?: DerivedPageContext): ChatChange[] {
  const snap = snapshot;
  const flow = page?.entity_ids.find(e => e.type === 'FLOW')?.id;
  if (flow && flow.split('@')[0] !== snap.flowId?.split('@')[0]) return [];
  if (!snap.currentYaml && !snap.flowId) {
    return [];
  }
  return [
    {
      currentYaml: snap.currentYaml,
      selectedNodeId: snap.selectedNodeId,
      validationErrors: snap.validationErrors,
    },
  ];
}
