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
