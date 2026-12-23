export { useAssistantSplit } from './hooks/useAssistantSplit';
export { AssistantSidebar } from './ui/AssistantSidebar';
export { useEmbeddedChat } from './hooks/embeddedChat';
export { AssistantOverlay } from './ui';
// Live Flow-Editor snapshot store: the editor domain publishes its unsaved
// state here so the assistant can inline it (P1-4). Re-exported from the barrel
// so the flow-editor imports it via `@domains/assistant` (not a deep import).
export { setFlowEditorLiveState, resetFlowEditorLiveState } from './model';
export type { FlowEditorLiveSnapshot } from './model';
export { setFlowDebugLiveState, setFlowDebugDraftState } from './model';
// Proposals (FEAT-1): the flow-editor consumes the latest flow_edit record to
// preview the assistant's YAML as an unsaved draft and to decide it in place.
export { useAssistantProposals } from './hooks';
export { decideAssistantProposal } from './api';
export { dismissAssistantProposal, flowEditPayloadOf, FLOW_EDIT_TYPE } from './model';
export type { AssistantProposal, FlowEditPayload, FlowEditDelta } from './model';

export { setBenchmarkLiveState } from './model/benchmarkLiveState';
export type { BenchmarkLiveContext } from './model/pageContext';
