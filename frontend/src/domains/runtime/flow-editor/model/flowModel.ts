/**
 * Модель редактируемого flow: дефолтная empty-структура + тип FlowModel.
 * Извлечено из useFlowEditor.js (emptyFlow константа, строки 77-98).
 */

import type { FlowMetadata } from '../../lib/types';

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

// These catalog fields are persisted alongside the graph YAML.
export function catalogFields(meta: FlowMetadata): string {
  return JSON.stringify([meta.codingAgent, meta.teamCode, meta.platformCode, meta.tags,
    meta.flowKind, meta.riskLevel, meta.scope, meta.lifecycleStatus, meta.forkedFrom]);
}
