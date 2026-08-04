/**
 * Reducer для generic catalog editor'а (skill / subagent). См. useCatalogEditor.ts.
 *
 * Заменяет 22 useState массовых batch-обновлений: applyLoadedFields (17 setters),
 * startCreate (19 setters), startDraftFromPublished (7 setters) и single-field form updates
 * теперь выражены как discriminated-union actions.
 *
 * Контракт public API useCatalogEditor НЕ меняется: поля CatalogEditorCoreApi остаются
 * идентичными; setters, которые хук возвращает, становятся dispatch-обёртками.
 *
 * Reducer pure: не импортирует lib/ (applyCatalogIdInput / applyCatalogScopeChange /
 * normalizePublicationStatus) — нормализация остается в handler'ах хука, reducer получает
 * уже нормализованный payload.
 */

import type { CatalogLoadedFields } from './catalogEditorTypes';
import type { CatalogVersionEntry, TagSelectOption } from '../model/types';

/** Дефолты для нового ресурса (передаются стратегией). */
export interface CatalogEditorDefaults {
  codingAgent: string;
  scope: string;
  platformCode: string;
  lifecycleStatus: string;
}

/** Состояние reducer'а. 21 поле; publishDialogOpen / publishVariant остаются useState в хуке
 *  (UI-флаги, локальные для диалогового окна, не коррелируют с бизнес-state). */
export interface CatalogEditorState {
  // identity / version
  selectedResourceId: string | null;
  resourceVersion: number;
  versionNumber: string;
  baseVersion: string;
  versionOptions: CatalogVersionEntry[];
  currentStatus: string;
  // form fields (resource body)
  name: string;
  description: string;
  resourceId: string;
  codingAgent: string;
  teamCode: string;
  scope: string;
  platformCode: string;
  tags: string[];
  tagOptions: TagSelectOption[];
  lifecycleStatus: string;
  publicationStatus: string;
  forkedFrom: string;
  // mode
  isNew: boolean;
  isEditing: boolean;
}

/** Side-обобщённая пара для ARTIFACT_LOADED / ARTIFACT_CLEAR. */
export type LabSide = 'A' | 'B';

export type CatalogEditorAction =
  // === mass-transitions ===
  /** = applyLoadedFields — 17 полей из API snapshot. publicationStatus уже нормализован. */
  | { type: 'LOAD_FIELDS'; fields: CatalogLoadedFields & { publicationStatus: string } }
  /** = startCreate — 19 полей сбрасываются в дефолт create-mode. */
  | { type: 'RESET_TO_CREATE' }
  /** = useEffect create-branch: isNew=true, isEditing=true. */
  | { type: 'ENTER_CREATE_MODE' }
  // === draft transitions ===
  /** = startDraftFromPublished (7 полей). */
  | {
      type: 'START_DRAFT_FROM_PUBLISHED';
      forkedFrom: string;
      baseVersion: string;
      draftForMajor: { resourceVersion: number; value: string } | null;
      nextDraftVersion: string;
    }
  /** = beginEditDraft (isEditing=true). Guard (canEditCurrentDraft) остаётся в handler'е. */
  | { type: 'BEGIN_EDIT_DRAFT' }
  // === collections (async-cache) ===
  | { type: 'SET_VERSION_OPTIONS'; options: CatalogVersionEntry[] }
  | { type: 'SET_TAG_OPTIONS'; options: TagSelectOption[] }
  // === single-field form updates (нормализованный value) ===
  | { type: 'SET_NAME'; value: string }
  | { type: 'SET_DESCRIPTION'; value: string }
  | { type: 'SET_RESOURCE_ID'; value: string }
  | { type: 'SET_CODING_AGENT'; value: string }
  | { type: 'SET_TEAM_CODE'; value: string }
  | { type: 'SET_PLATFORM_CODE'; value: string }
  | { type: 'SET_TAGS'; value: string[] }
  | { type: 'SET_LIFECYCLE_STATUS'; value: string }
  // === composed scope change (applyCatalogScopeChange выполнен в handler'е) ===
  | { type: 'APPLY_SCOPE_CHANGE'; scope: string; id: string };

/** Фабрика reducer'а: захватывает defaults в замыкании (reducer pure по отношению к action). */
export function createCatalogEditorReducer(
  defaults: CatalogEditorDefaults,
): (state: CatalogEditorState, action: CatalogEditorAction) => CatalogEditorState {
  return function catalogEditorReducer(state, action): CatalogEditorState {
    switch (action.type) {
      case 'LOAD_FIELDS': {
        const f = action.fields;
        return {
          ...state,
          selectedResourceId: f.resourceId,
          resourceId: f.resourceId,
          name: f.name,
          description: f.description,
          codingAgent: f.codingAgent || defaults.codingAgent,
          teamCode: f.teamCode,
          platformCode: f.platformCode || defaults.platformCode,
          tags: f.tags,
          scope: f.scope || defaults.scope,
          lifecycleStatus: f.lifecycleStatus || defaults.lifecycleStatus,
          forkedFrom: f.forkedFrom,
          resourceVersion: f.resourceVersion,
          versionNumber: f.version,
          currentStatus: f.status,
          publicationStatus: f.publicationStatus,
          isNew: false,
          isEditing: false,
        };
      }
      case 'RESET_TO_CREATE':
        return {
          ...state,
          selectedResourceId: null,
          resourceVersion: 0,
          versionNumber: '',
          baseVersion: '',
          versionOptions: [],
          currentStatus: 'draft',
          name: '',
          description: '',
          resourceId: '',
          codingAgent: defaults.codingAgent,
          teamCode: '',
          scope: defaults.scope,
          platformCode: defaults.platformCode,
          tags: [],
          tagOptions: state.tagOptions,
          lifecycleStatus: defaults.lifecycleStatus,
          publicationStatus: '',
          forkedFrom: '',
          isNew: true,
          isEditing: true,
        };
      case 'ENTER_CREATE_MODE':
        return { ...state, isNew: true, isEditing: true };
      case 'START_DRAFT_FROM_PUBLISHED': {
        const { forkedFrom, baseVersion, draftForMajor, nextDraftVersion } = action;
        return {
          ...state,
          forkedFrom,
          baseVersion,
          currentStatus: 'draft',
          publicationStatus: 'draft',
          isEditing: true,
          resourceVersion: draftForMajor ? draftForMajor.resourceVersion : 0,
          versionNumber: draftForMajor?.value || nextDraftVersion,
        };
      }
      case 'BEGIN_EDIT_DRAFT':
        return { ...state, isEditing: true };
      case 'SET_VERSION_OPTIONS':
        return { ...state, versionOptions: action.options };
      case 'SET_TAG_OPTIONS':
        return { ...state, tagOptions: action.options };
      case 'SET_NAME':
        return { ...state, name: action.value };
      case 'SET_DESCRIPTION':
        return { ...state, description: action.value };
      case 'SET_RESOURCE_ID':
        return { ...state, resourceId: action.value };
      case 'SET_CODING_AGENT':
        return { ...state, codingAgent: action.value };
      case 'SET_TEAM_CODE':
        return { ...state, teamCode: action.value };
      case 'SET_PLATFORM_CODE':
        return { ...state, platformCode: action.value };
      case 'SET_TAGS':
        return { ...state, tags: action.value };
      case 'SET_LIFECYCLE_STATUS':
        return { ...state, lifecycleStatus: action.value };
      case 'APPLY_SCOPE_CHANGE':
        return { ...state, scope: action.scope, resourceId: action.id };
      default: {
        // exhaustive check
        const _: never = action;
        void _;
        return state;
      }
    }
  };
}

/** Initial state для useReducer. isCreateRoute определяет initial currentStatus. */
export function createInitialCatalogEditorState(opts: {
  isCreateRoute: boolean;
  defaults: CatalogEditorDefaults;
  initialTagOptions?: TagSelectOption[];
}): CatalogEditorState {
  const { isCreateRoute, defaults, initialTagOptions = [] } = opts;
  return {
    selectedResourceId: null,
    resourceVersion: 0,
    versionNumber: '',
    baseVersion: '',
    versionOptions: [],
    currentStatus: isCreateRoute ? 'draft' : '',
    name: '',
    description: '',
    resourceId: '',
    codingAgent: defaults.codingAgent,
    teamCode: '',
    scope: defaults.scope,
    platformCode: defaults.platformCode,
    tags: [],
    tagOptions: initialTagOptions,
    lifecycleStatus: defaults.lifecycleStatus,
    publicationStatus: '',
    forkedFrom: '',
    isNew: true,
    isEditing: isCreateRoute,
  };
}
