// Cross-domain snapshot store for the Flow Editor's LIVE (unsaved) state.
//
// The Flow Editor (feature: runtime/flow-editor) WRITES into this module; the assistant
// READS it at send-time when the user is on the FLOW_EDITOR screen. This keeps
// the coupling one-directional: the editor reaches into the assistant's barrel
// (`@domains/assistant`) to publish its snapshot, while the assistant never
// imports editor internals (which would violate the cross-domain boundary in
// eslint.config.js). Pure module-level state — no React, no api — so it lives in
// the model layer and both domains can import it.

import type { ChatChange } from './pageContext';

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

// Client-side cap on the live YAML we ship to the backend (the backend re-caps
// via PageDataFence, but this keeps the request body small up front).
const LIVE_YAML_CAP = 16_000;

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
 * or an empty editor). Head-caps the YAML so a single request stays bounded.
 */
export function buildFlowEditorChanges(): ChatChange[] {
  const snap = snapshot;
  if (!snap.currentYaml && !snap.flowId) {
    return [];
  }
  const yaml = snap.currentYaml;
  const cappedYaml = yaml.length > LIVE_YAML_CAP
    ? yaml.slice(0, LIVE_YAML_CAP) + '…[truncated]'
    : yaml;
  return [
    {
      currentYaml: cappedYaml,
      selectedNodeId: snap.selectedNodeId,
      validationErrors: snap.validationErrors,
    },
  ];
}
