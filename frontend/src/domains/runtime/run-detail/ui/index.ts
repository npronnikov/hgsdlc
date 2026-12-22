/**
 * Витрина ui-слоя домена runtime/run-detail.
 *
 * Все Props-типы для компонентов лежат в model/types.ts и реэкспортируются через
 * '../model' (чтобы избежать дублирования имён типов в barrel). Здесь — только
 * сами компоненты.
 */

export { NodeDetailPanel, default as NodeDetailPanelDefault } from './NodeDetailPanel';
export { AuditTab, default as AuditTabDefault } from './AuditTab';
export { NodeExecDuration, default as NodeExecDurationDefault } from './NodeExecDuration';
export { RunCodeEditor, default as RunCodeEditorDefault } from './RunCodeEditor';
export { HumanGatePanel, default as HumanGatePanelDefault } from './HumanGatePanel';
export { PublishPipeline } from './PublishPipeline';
export { CopyOutput } from './CopyOutput';
export { ExternalGatePanel } from './ExternalGatePanel';
export { RunElapsed } from './RunInfoTab';
export { NodeLogViewer } from './NodeLogViewer';
export { NodeLogJumpControl } from './NodeLogJumpControl';
export { NodeSkillsList } from './NodeSkillsList';
export { NodeExecutionContextView } from './NodeExecutionContextView';
export { RunInfoTab, RunTakeoverTab } from './RunInfoTab';
