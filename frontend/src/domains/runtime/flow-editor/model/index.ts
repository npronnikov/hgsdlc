/**
 * Витрина editor/model flow-editor: пустая модель flow + агрегации версий.
 */

export { emptyFlow, type FlowModel } from './flowModel';
export {
  type VersionEntry,
  getLatestVersion,
  getMaxPublishedMajor,
  getMaxPublishedMinorForMajor,
  getDraftForMajor,
  DEFAULT_VERSION,
} from './versionAggregations';
