/**
 * Витрина ui-слоя домена runtime/run-detail.
 *
 * Все Props-типы для компонентов лежат в model/types.ts и реэкспортируются через
 * '../model' (чтобы избежать дублирования имён типов в barrel). Здесь — только
 * сами компоненты.
 */

export { NodeDetailPanel, default as NodeDetailPanelDefault } from './NodeDetailPanel';
export { AuditTab, default as AuditTabDefault } from './AuditTab';
export { LiveGraph } from './LiveGraph';
export { NodeExecDuration, default as NodeExecDurationDefault } from './NodeExecDuration';
export { RunCodeEditor, default as RunCodeEditorDefault } from './RunCodeEditor';
export { HumanGatePanel, default as HumanGatePanelDefault } from './HumanGatePanel';
export { PublishPipeline } from './PublishPipeline';
export { NodeLogViewer } from './NodeLogViewer';
export { NodeSkillsList } from './NodeSkillsList';
export { NodeExecutionContextView } from './NodeExecutionContextView';
export { RunInfoTab, RunTakeoverTab } from './RunInfoTab';
