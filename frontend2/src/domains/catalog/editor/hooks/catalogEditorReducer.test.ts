/**
 * Characterization-тесты для catalogEditorReducer. Каждое action тестируется в изоляции:
 * prevState → action → nextState. Fixture'ы покрывают edge-cases (пустые optional-поля,
 * применение defaults, draftForMajor branch).
 */

import { describe, it, expect } from 'vitest';
import {
  createCatalogEditorReducer,
  createInitialCatalogEditorState,
  type CatalogEditorAction,
  type CatalogEditorDefaults,
} from './catalogEditorReducer';
import type { CatalogLoadedFields } from './catalogEditorTypes';
import type { CatalogVersionEntry, TagSelectOption } from '../model/types';

const DEFAULTS: CatalogEditorDefaults = {
  codingAgent: 'qwen',
  scope: 'organization',
  platformCode: 'linux',
  lifecycleStatus: 'active',
};

const reducer = createCatalogEditorReducer(DEFAULTS);

function makeState(overrides: Partial<ReturnType<typeof createInitialCatalogEditorState>> = {}) {
  return { ...createInitialCatalogEditorState({ isCreateRoute: false, defaults: DEFAULTS }), ...overrides };
}

const loadedFields: CatalogLoadedFields & { publicationStatus: string } = {
  resourceId: 'skill-123',
  version: '1.2',
  name: 'My Skill',
  description: 'desc',
  codingAgent: 'qwen',
  teamCode: 'team-a',
  scope: 'organization',
  platformCode: 'linux',
  tags: ['ai', 'flow'],
  lifecycleStatus: 'active',
  forkedFrom: '',
  resourceVersion: 5,
  status: 'published',
  publicationStatus: 'published',
};

describe('catalogEditorReducer', () => {
  describe('LOAD_FIELDS', () => {
    it('применяет все 17 полей из snapshot и сбрасывает isNew/isEditing', () => {
      const prev = makeState({ isNew: true, isEditing: true, name: 'старое' });
      const next = reducer(prev, { type: 'LOAD_FIELDS', fields: loadedFields });
      expect(next).toMatchObject({
        selectedResourceId: 'skill-123',
        resourceId: 'skill-123',
        name: 'My Skill',
        description: 'desc',
        codingAgent: 'qwen',
        teamCode: 'team-a',
        platformCode: 'linux',
        tags: ['ai', 'flow'],
        scope: 'organization',
        lifecycleStatus: 'active',
        forkedFrom: '',
        resourceVersion: 5,
        versionNumber: '1.2',
        currentStatus: 'published',
        publicationStatus: 'published',
        isNew: false,
        isEditing: false,
      });
    });

    it('применяет defaults для пустых optional codingAgent/platformCode/scope/lifecycleStatus', () => {
      const prev = makeState();
      const next = reducer(prev, {
        type: 'LOAD_FIELDS',
        fields: { ...loadedFields, codingAgent: '', platformCode: '', scope: '', lifecycleStatus: '' },
      });
      expect(next.codingAgent).toBe(DEFAULTS.codingAgent);
      expect(next.platformCode).toBe(DEFAULTS.platformCode);
      expect(next.scope).toBe(DEFAULTS.scope);
      expect(next.lifecycleStatus).toBe(DEFAULTS.lifecycleStatus);
    });

    it('сохраняет tagOptions/versionOptions от предыдущего state', () => {
      const tagOptions: TagSelectOption[] = [{ value: 'x', label: 'X' }];
      const versionOptions: CatalogVersionEntry[] = [
        { value: '1.0', status: 'published', resourceVersion: 1, scope: 'organization' },
      ];
      const prev = makeState({ tagOptions, versionOptions });
      const next = reducer(prev, { type: 'LOAD_FIELDS', fields: loadedFields });
      expect(next.tagOptions).toBe(tagOptions);
      expect(next.versionOptions).toBe(versionOptions);
    });
  });

  describe('RESET_TO_CREATE', () => {
    it('сбрасывает все 19 полей в дефолт и выставляет isNew/isEditing=true', () => {
      const prev = makeState({
        selectedResourceId: 'old',
        name: 'old name',
        versionNumber: '2.0',
        tags: ['a', 'b'],
        resourceVersion: 10,
        isNew: false,
        isEditing: false,
      });
      const next = reducer(prev, { type: 'RESET_TO_CREATE' });
      expect(next).toMatchObject({
        selectedResourceId: null,
        resourceVersion: 0,
        versionNumber: '',
        baseVersion: '',
        versionOptions: [],
        currentStatus: 'draft',
        name: '',
        description: '',
        resourceId: '',
        codingAgent: DEFAULTS.codingAgent,
        teamCode: '',
        scope: DEFAULTS.scope,
        platformCode: DEFAULTS.platformCode,
        tags: [],
        lifecycleStatus: DEFAULTS.lifecycleStatus,
        publicationStatus: '',
        forkedFrom: '',
        isNew: true,
        isEditing: true,
      });
    });

    it('сохраняет tagOptions (теги — async-cache, не сбрасываются при startCreate)', () => {
      const tagOptions: TagSelectOption[] = [{ value: 'x', label: 'X' }];
      const prev = makeState({ tagOptions });
      const next = reducer(prev, { type: 'RESET_TO_CREATE' });
      expect(next.tagOptions).toBe(tagOptions);
    });
  });

  describe('ENTER_CREATE_MODE', () => {
    it('выставляет только isNew/isEditing=true, остальное не трогает', () => {
      const prev = makeState({ name: 'что-то', isNew: false, isEditing: false });
      const next = reducer(prev, { type: 'ENTER_CREATE_MODE' });
      expect(next.isNew).toBe(true);
      expect(next.isEditing).toBe(true);
      expect(next.name).toBe('что-то');
    });
  });

  describe('START_DRAFT_FROM_PUBLISHED', () => {
    it('без draftForMajor: resourceVersion=0, versionNumber=nextDraftVersion', () => {
      const prev = makeState();
      const next = reducer(prev, {
        type: 'START_DRAFT_FROM_PUBLISHED',
        forkedFrom: 'skill-1@1.0',
        baseVersion: '1.0',
        draftForMajor: null,
        nextDraftVersion: '1.1',
      });
      expect(next).toMatchObject({
        forkedFrom: 'skill-1@1.0',
        baseVersion: '1.0',
        currentStatus: 'draft',
        publicationStatus: 'draft',
        isEditing: true,
        resourceVersion: 0,
        versionNumber: '1.1',
      });
    });

    it('с draftForMajor: берёт его resourceVersion и value', () => {
      const prev = makeState();
      const next = reducer(prev, {
        type: 'START_DRAFT_FROM_PUBLISHED',
        forkedFrom: '',
        baseVersion: '2.0',
        draftForMajor: { resourceVersion: 7, value: '2.1-draft' },
        nextDraftVersion: '2.1',
      });
      expect(next.resourceVersion).toBe(7);
      expect(next.versionNumber).toBe('2.1-draft');
    });
  });

  describe('BEGIN_EDIT_DRAFT', () => {
    it('выставляет isEditing=true', () => {
      const prev = makeState({ isEditing: false });
      const next = reducer(prev, { type: 'BEGIN_EDIT_DRAFT' });
      expect(next.isEditing).toBe(true);
    });
  });

  describe('SET_VERSION_OPTIONS / SET_TAG_OPTIONS', () => {
    it('SET_VERSION_OPTIONS заменяет versionOptions', () => {
      const prev = makeState();
      const options: CatalogVersionEntry[] = [
        { value: '1.0', status: 'published', resourceVersion: 1, scope: 'organization' },
      ];
      const next = reducer(prev, { type: 'SET_VERSION_OPTIONS', options });
      expect(next.versionOptions).toBe(options);
    });

    it('SET_TAG_OPTIONS заменяет tagOptions', () => {
      const prev = makeState();
      const options: TagSelectOption[] = [{ value: 'a', label: 'A' }];
      const next = reducer(prev, { type: 'SET_TAG_OPTIONS', options });
      expect(next.tagOptions).toBe(options);
    });
  });

  describe('single-field updates', () => {
    it('SET_NAME', () => {
      const next = reducer(makeState(), { type: 'SET_NAME', value: 'new' });
      expect(next.name).toBe('new');
    });
    it('SET_DESCRIPTION', () => {
      const next = reducer(makeState(), { type: 'SET_DESCRIPTION', value: 'd' });
      expect(next.description).toBe('d');
    });
    it('SET_RESOURCE_ID', () => {
      const next = reducer(makeState(), { type: 'SET_RESOURCE_ID', value: 'id-1' });
      expect(next.resourceId).toBe('id-1');
    });
    it('SET_CODING_AGENT', () => {
      const next = reducer(makeState(), { type: 'SET_CODING_AGENT', value: 'gpt' });
      expect(next.codingAgent).toBe('gpt');
    });
    it('SET_TEAM_CODE', () => {
      const next = reducer(makeState(), { type: 'SET_TEAM_CODE', value: 't1' });
      expect(next.teamCode).toBe('t1');
    });
    it('SET_PLATFORM_CODE', () => {
      const next = reducer(makeState(), { type: 'SET_PLATFORM_CODE', value: 'mac' });
      expect(next.platformCode).toBe('mac');
    });
    it('SET_TAGS', () => {
      const next = reducer(makeState(), { type: 'SET_TAGS', value: ['x'] });
      expect(next.tags).toEqual(['x']);
    });
    it('SET_LIFECYCLE_STATUS', () => {
      const next = reducer(makeState(), { type: 'SET_LIFECYCLE_STATUS', value: 'deprecated' });
      expect(next.lifecycleStatus).toBe('deprecated');
    });
  });

  describe('APPLY_SCOPE_CHANGE', () => {
    it('сетит scope и id одновременно (нормализация выполнена в handler)', () => {
      const prev = makeState({ scope: 'team', resourceId: 'old' });
      const next = reducer(prev, { type: 'APPLY_SCOPE_CHANGE', scope: 'organization', id: 'new-id' });
      expect(next.scope).toBe('organization');
      expect(next.resourceId).toBe('new-id');
    });
  });

  describe('createInitialCatalogEditorState', () => {
    it('isCreateRoute=true → currentStatus="draft", isEditing=true', () => {
      const s = createInitialCatalogEditorState({ isCreateRoute: true, defaults: DEFAULTS });
      expect(s.currentStatus).toBe('draft');
      expect(s.isEditing).toBe(true);
      expect(s.isNew).toBe(true);
      expect(s.codingAgent).toBe(DEFAULTS.codingAgent);
    });

    it('isCreateRoute=false → currentStatus="", isEditing=false', () => {
      const s = createInitialCatalogEditorState({ isCreateRoute: false, defaults: DEFAULTS });
      expect(s.currentStatus).toBe('');
      expect(s.isEditing).toBe(false);
    });

    it('принимает initialTagOptions', () => {
      const tagOptions: TagSelectOption[] = [{ value: 'x', label: 'X' }];
      const s = createInitialCatalogEditorState({
        isCreateRoute: false,
        defaults: DEFAULTS,
        initialTagOptions: tagOptions,
      });
      expect(s.tagOptions).toBe(tagOptions);
    });
  });

  describe('exhaustive action type check', () => {
    it('unknown action type возвращает state as-is (default branch)', () => {
      const prev = makeState({ name: 'before' });
      const action = { type: 'UNKNOWN' } as unknown as CatalogEditorAction;
      const next = reducer(prev, action as never);
      expect(next).toBe(prev);
    });
  });
});
