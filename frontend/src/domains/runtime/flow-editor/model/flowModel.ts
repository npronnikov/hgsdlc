/**
 * Модель редактируемого flow: дефолтная empty-структура + тип FlowModel.
 * Извлечено из useFlowEditor.js (emptyFlow константа, строки 77-98).
 */

import type { FlowGraphNode, FlowMetadata } from '../../lib/types';

/** Дефолтная мета нового flow (source: useFlowEditor.js:77). */
export const emptyFlow: FlowMetadata = {
  title: '',
  flowId: '',
  description: '',
  startNodeId: '',
  failureNodeId: '',
  codingAgent: '',
  canonicalName: '',
  teamCode: '',
  platformCode: 'FRONT',
  tags: [],
  flowKind: '',
  riskLevel: '',
  scope: 'team',
  forkedFrom: '',
  lifecycleStatus: 'active',
  publicationStatus: 'draft',
  failOnMissingDeclaredOutput: false,
  failOnMissingExpectedMutation: false,
  multirepository: false,
  responseSchema: '',
};

/** FlowModel = alias FlowMetadata (для семантики "редактируемая модель"). */
export type FlowModel = FlowMetadata;

// Catalog fields live outside the YAML. The inspector also retains handler rows
// while their name or destination is incomplete and the serializer omits them.
export function editorDraftFields(meta: FlowMetadata, nodes: FlowGraphNode[]): string {
  const handlers = nodes.filter(node => node.data.customHandlers?.length)
    .map(node => [node.id, node.data.customHandlers]);
  return JSON.stringify([meta.codingAgent, meta.teamCode, meta.platformCode, meta.tags,
    meta.flowKind, meta.riskLevel, meta.scope, meta.lifecycleStatus, meta.forkedFrom, handlers]);
}
