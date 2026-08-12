export { AssistantOverlay } from './ui';
// Live Flow-Editor snapshot store: the editor domain publishes its unsaved
// state here so the assistant can inline it (P1-4). Re-exported from the barrel
// so the flow-editor imports it via `@domains/assistant` (not a deep import).
export { setFlowEditorLiveState, resetFlowEditorLiveState } from './model';
export type { FlowEditorLiveSnapshot } from './model';
