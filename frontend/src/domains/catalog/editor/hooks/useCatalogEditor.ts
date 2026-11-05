/**
 * useCatalogEditor — generic state-каркас редактора каталога (skill/subagent).
 *
 * Дедупликация useSkillEditor (~941L) и useSubagentEditor (~534L): общий state-движок
 * вынесен сюда, resource-specific части (поля, API, side-эффекты) — передаются через
 * стратегию `CatalogEditorStrategy` (типы в ./catalogEditorTypes.ts). apiRequest НЕ
 * дублируется (R5) — стратегия делегирует в существующие api/skillApi.ts и api/subagentApi.ts.
 *
 * Контракт: обёртки `useSkillEditor` / `useSubagentEditor` возвращают СВОИ типы,
 * расширяя generic результат resource-specific state/actions (packageFiles /
 * frontmatterSummary / definitionContent / file-tree ops).
 *
 * Что здесь: state + refs + load/version-switch/start flows + save + derived + publish dialog.
 *
 * Паттерн вызова: обёртка сначала объявляет resource-specific state (через useState),
 * потом строит strategy с замыканиями на эти setters, потом зовёт useCatalogEditor(strategy).
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  useAuth,
  canEditCatalog,
  message,
  toRussianError,
  useServerFeedback,
} from '@shared/index';
import { applyCatalogIdInput, applyCatalogScopeChange } from '../../lib/catalogIdScope';
import { DEFAULT_VERSION, parseMajorMinor } from '../../lib/versionMath';
import { hasPublishedOrganizationConflict } from '../../lib/catalogPublishGuard';
import {
  getDraftForMajor,
  getLatestVersion,
  getMaxPublishedMajor,
  getMaxPublishedMinorForMajor,
} from '../model/versionAggregations';
import type { CatalogVersionEntry, TagSelectOption } from '../model/types';
import type {
  CatalogEditorCoreApi,
  CatalogLoadedFields,
  UseCatalogEditorOptions,
} from './catalogEditorTypes';

/** LOCKED_PUBLICATION_STATUSES — блокируют редактирование после запроса публикации. */
export const LOCKED_PUBLICATION_STATUSES = new Set([
  'pending_approval', 'approved', 'publishing', 'published',
]);

export type { CatalogResourceKind } from './catalogEditorTypes';

/** Нормализация publicationStatus из ответа api (общая часть skill/subagent). */
export function normalizePublicationStatus(publication: string, status: string): string {
  return publication || (status === 'published' ? 'published' : '');
}

/** Generic core hook. Обёртки расширяют результат resource-specific state/actions. */
export function useCatalogEditor<Snapshot>(
  options: UseCatalogEditorOptions<Snapshot>,
): CatalogEditorCoreApi<Snapshot> {
  const { strategy, resourceIdParam, isCreateRoute } = options;
  const { t } = useTranslation();
  const { user } = useAuth();
  const canManageCatalog = canEditCatalog(user);
  const s = strategy;

  // === state ===========================================================
  const [selectedResourceId, setSelectedResourceId] = useState<string | null>(null);
  const [resourceVersion, setResourceVersion] = useState<number>(0);
  const [versionNumber, setVersionNumber] = useState<string>('');
  const [baseVersion, setBaseVersion] = useState<string>('');
  const [versionOptions, setVersionOptions] = useState<CatalogVersionEntry[]>([]);
  const [currentStatus, setCurrentStatus] = useState<string>(isCreateRoute ? 'draft' : '');
  const [name, setName] = useState<string>('');
  const [description, setDescription] = useState<string>('');
  const [resourceId, setResourceId] = useState<string>('');
  const [codingAgent, setCodingAgent] = useState<string>(s.defaultCodingAgent);
  const [teamCode, setTeamCode] = useState<string>('');
  const [scope, setScope] = useState<string>(s.defaultScope);
  const [platformCode, setPlatformCode] = useState<string>(s.defaultPlatformCode);
  const [tags, setTags] = useState<string[]>([]);
  const [tagOptions, setTagOptions] = useState<TagSelectOption[]>([]);
  const [lifecycleStatus, setLifecycleStatus] = useState<string>(s.defaultLifecycleStatus);
  const [publicationStatus, setPublicationStatus] = useState<string>('');
  const [forkedFrom, setForkedFrom] = useState<string>('');
  const [isNew, setIsNew] = useState<boolean>(true);
  const [isEditing, setIsEditing] = useState<boolean>(isCreateRoute);
  const [publishDialogOpen, setPublishDialogOpen] = useState<boolean>(false);
  const [publishVariant, setPublishVariant] = useState<'minor' | 'major'>('minor');

  // === refs (sync-эквиваленты state для async callbacks) ================
  const resourceIdRef = useRef(resourceId); resourceIdRef.current = resourceId;
  const scopeRef = useRef(scope); scopeRef.current = scope;
  const resourceVersionRef = useRef(resourceVersion); resourceVersionRef.current = resourceVersion;
  const versionNumberRef = useRef(versionNumber); versionNumberRef.current = versionNumber;
  const baseVersionRef = useRef(baseVersion); baseVersionRef.current = baseVersion;
  const versionOptionsRef = useRef(versionOptions); versionOptionsRef.current = versionOptions;
  const selectedResourceIdRef = useRef(selectedResourceId); selectedResourceIdRef.current = selectedResourceId;

  // Персистентная диагностика save/publish (сводка + поля controlled-формы).
  const saveFeedback = useServerFeedback();
  const { begin: feedbackBegin, isCurrent: feedbackIsCurrent, fail: feedbackFail,
    clear: feedbackClear, onFieldEdit } = saveFeedback;

  useEffect(() => {
    feedbackClear();
  }, [resourceIdParam, isCreateRoute, s.kind, user?.id, user?.username, canManageCatalog, feedbackClear]);

  // === helpers =========================================================
  const applyLoadedFields = useCallback((fields: CatalogLoadedFields): void => {
    feedbackClear();
    setSelectedResourceId(fields.resourceId);
    setResourceId(fields.resourceId);
    setName(fields.name);
    setDescription(fields.description);
    setCodingAgent(fields.codingAgent || s.defaultCodingAgent);
    setTeamCode(fields.teamCode);
    setPlatformCode(fields.platformCode || s.defaultPlatformCode);
    setTags(fields.tags);
    setScope(fields.scope || s.defaultScope);
    setLifecycleStatus(fields.lifecycleStatus || s.defaultLifecycleStatus);
    setForkedFrom(fields.forkedFrom);
    setResourceVersion(fields.resourceVersion);
    setVersionNumber(fields.version);
    setCurrentStatus(fields.status);
    setPublicationStatus(normalizePublicationStatus(fields.publicationStatus, fields.status));
    setIsNew(false);
    setIsEditing(false);
  }, [s, feedbackClear]);

  const applySnapshot = useCallback((snapshot: Snapshot): void => {
    s.onApplySnapshot?.(snapshot);
    applyLoadedFields(s.toLoadedFields(snapshot));
  }, [applyLoadedFields, s]);

  const loadVersions = useCallback(async (targetId: string): Promise<CatalogVersionEntry[]> => {
    if (!targetId) return [];
    const loaded = await s.loadVersions(targetId);
    setVersionOptions(loaded);
    return loaded;
  }, [s]);

  const loadResourceData = useCallback(async (targetId: string): Promise<void> => {
    try {
      const snapshot = await s.loadResource(targetId);
      applySnapshot(snapshot);
      await loadVersions(targetId);
    } catch (err) {
      // Порт SkillEditor.jsx:266-274: «Skill not found:» → открыть предзаполненную
      // форму создания для запрошенного id (skill-only; стратегия задаёт фрагмент+колбэк).
      const rawMessage = String((err as Error)?.message ?? '');
      if (s.notFoundMessageFragment && rawMessage.includes(s.notFoundMessageFragment) && s.onLoadNotFound) {
        s.onLoadNotFound(targetId);
        return;
      }
      message.errorFrom(err, s.loadErrorMessage);
    }
  }, [applySnapshot, loadVersions, s]);

  // === effects =========================================================
  useEffect(() => {
    void (async (): Promise<void> => {
      try {
        setTagOptions(await s.loadTags());
      } catch {
        setTagOptions([]);
      }
    })();
    if (isCreateRoute || !resourceIdParam) {
      setIsNew(true);
      setIsEditing(true);
      return;
    }
    void loadResourceData(resourceIdParam);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [isCreateRoute, resourceIdParam, s.kind]);

  // === version switch ==================================================
  const loadVersion = useCallback(async (value: string): Promise<void> => {
    const currentSelected = selectedResourceIdRef.current;
    if (!currentSelected || !value) return;
    try {
      applySnapshot(await s.fetchVersion(currentSelected, value));
    } catch (err) {
      message.errorFrom(err, s.versionErrorMessage);
    }
  }, [applySnapshot, s]);

  // === scope / id change ==============================================
  const handleResourceIdChange = useCallback((value: string): void => {
    onFieldEdit(s.kind === 'skill' ? 'skill_id' : 'subagent_id');
    setResourceId(applyCatalogIdInput(value));
  }, [onFieldEdit, s.kind]);
  const handleScopeChange = useCallback((value: string): void => {
    onFieldEdit('scope');
    const result = applyCatalogScopeChange(value, resourceIdRef.current);
    setScope(result.scope);
    setResourceId(result.id);
  }, [onFieldEdit]);

  // === derived values ==================================================
  const latestPublishedVersion = useMemo(
    () => getLatestVersion(versionOptions, 'published'),
    [versionOptions],
  );
  const currentParsed = useMemo(
    () => parseMajorMinor(versionNumber || baseVersion || latestPublishedVersion || DEFAULT_VERSION),
    [versionNumber, baseVersion, latestPublishedVersion],
  );
  const currentMajor = currentParsed.valid ? currentParsed.major : parseMajorMinor(DEFAULT_VERSION).major;
  const maxMinorForMajor = useMemo(
    () => getMaxPublishedMinorForMajor(versionOptions, currentMajor),
    [versionOptions, currentMajor],
  );
  const nextDraftVersion = maxMinorForMajor !== null
    ? `${currentMajor}.${maxMinorForMajor + 1}`
    : (currentMajor === parseMajorMinor(DEFAULT_VERSION).major && !latestPublishedVersion
      ? DEFAULT_VERSION : `${currentMajor}.0`);
  const draftForMajor = useMemo(
    () => getDraftForMajor(versionOptions, currentMajor),
    [versionOptions, currentMajor],
  );
  const publishVersion = draftForMajor ? draftForMajor.value : nextDraftVersion;
  const maxPublishedMajor = useMemo(() => getMaxPublishedMajor(versionOptions), [versionOptions]);
  const releaseVersion = `${maxPublishedMajor === null ? 1 : maxPublishedMajor + 1}.0`;
  const publicationStatusValue = (publicationStatus || '').toLowerCase();
  const hasPublicationRequest = LOCKED_PUBLICATION_STATUSES.has(publicationStatusValue);
  const canEditCurrentDraft = canManageCatalog && currentStatus === 'draft' && !hasPublicationRequest;
  // Отозвать можно только собственную незакрытую заявку: approved/publishing/published уже
  // ушли в пайплайн, их откатывает не автор.
  const canWithdrawPublication = canManageCatalog
    && currentStatus === 'draft'
    && publicationStatusValue === 'pending_approval';

  // === save flow =======================================================
  const saveInternal = useCallback(async (
    saveArgs: { publish?: boolean; release?: boolean } = {},
  ): Promise<boolean> => {
    if (!s.validateBeforeSave({ scope: scopeRef.current })) return false;
    const publish = Boolean(saveArgs.publish);
    const release = Boolean(saveArgs.release);
    const currentResourceId = resourceIdRef.current.trim();
    const baseVersionValue = baseVersionRef.current
      || versionNumberRef.current || latestPublishedVersion || DEFAULT_VERSION;
    if (
      publish && scopeRef.current === (s.organizationConflictScope ?? 'organization')
      && s.confirmOrganizationReplace
      && hasPublishedOrganizationConflict(versionOptionsRef.current)
      && !(await s.confirmOrganizationReplace(currentResourceId, versionOptionsRef.current))
    ) {
      return false;
    }
    const feedbackToken = feedbackBegin();
    try {
      const snapshot = await s.saveResource(currentResourceId, {
        publish, release, baseVersion: baseVersionValue, resourceVersion: resourceVersionRef.current,
      });
      if (!feedbackIsCurrent(feedbackToken)) return false;
      feedbackClear();
      message.success(publish ? s.publishSuccessMessage(scopeRef.current) : s.saveSuccessMessage);
      s.onSaveSuccess?.(snapshot, {
        publish, release, baseVersion: baseVersionValue, resourceVersion: resourceVersionRef.current,
      });
      applySnapshot(snapshot);
      await loadVersions(currentResourceId);
      setPublishDialogOpen(false);
      return true;
    } catch (err) {
      if (!feedbackIsCurrent(feedbackToken)) return false;
      // черновик (поля/YAML/файлы) остаётся нетронутым; причина — в сводке и полях
      feedbackFail(feedbackToken, err);
      if (s.onSaveError) {
        s.onSaveError(err, publish);
      } else if (s.saveErrorRussianTitle) {
        message.error(toRussianError((err as Error)?.message, s.saveErrorRussianTitle));
      } else {
        message.error(publish ? t('catalog.failedPublish') : t('catalog.failedSave'));
      }
      return false;
    }
  }, [applySnapshot, latestPublishedVersion, loadVersions, s, t,
    feedbackBegin, feedbackIsCurrent, feedbackFail, feedbackClear]);

  // === start new / draft ==============================================
  const startCreate = useCallback((): void => {
    feedbackClear();
    setSelectedResourceId(null);
    setResourceVersion(0);
    setVersionNumber('');
    setBaseVersion('');
    setVersionOptions([]);
    setCurrentStatus('draft');
    setName('');
    setDescription('');
    setResourceId('');
    setCodingAgent(s.defaultCodingAgent);
    setTeamCode('');
    setScope(s.defaultScope);
    setPlatformCode(s.defaultPlatformCode);
    setTags([]);
    setLifecycleStatus(s.defaultLifecycleStatus);
    setPublicationStatus('');
    setForkedFrom('');
    setIsNew(true);
    setIsEditing(true);
    s.resetResourceState?.();
  }, [s, feedbackClear]);

  const beginEditDraft = useCallback((): void => {
    if (!canEditCurrentDraft) return;
    setIsEditing(true);
  }, [canEditCurrentDraft]);

  const startDraftFromPublished = useCallback((): void => {
    if (!canManageCatalog) return;
    if (!latestPublishedVersion) {
      message.error(t('catalog.publishedRequired', { kind: s.kind }));
      return;
    }
    feedbackClear();
    const sourceId = selectedResourceIdRef.current || resourceIdRef.current;
    if (sourceId && latestPublishedVersion) setForkedFrom(`${sourceId}@${latestPublishedVersion}`);
    setBaseVersion(latestPublishedVersion);
    setCurrentStatus('draft');
    setPublicationStatus('draft');
    setIsEditing(true);
    if (draftForMajor) {
      setResourceVersion(draftForMajor.resourceVersion);
      setVersionNumber(draftForMajor.value || nextDraftVersion);
      return;
    }
    setResourceVersion(0);
    setVersionNumber(nextDraftVersion);
  }, [canManageCatalog, draftForMajor, latestPublishedVersion, nextDraftVersion, s, t, feedbackClear]);

  // === publish dialog ==================================================
  const openPublishDialog = useCallback((): void => {
    setPublishVariant('minor');
    setPublishDialogOpen(true);
  }, []);
  const closePublishDialog = useCallback((): void => {
    setPublishDialogOpen(false);
  }, []);
  const confirmPublish = useCallback(async (): Promise<void> => {
    await saveInternal({ publish: true, release: publishVariant === 'major' });
  }, [publishVariant, saveInternal]);

  const setNameTracked = useCallback((value: string): void => {
    onFieldEdit('name');
    setName(value);
  }, [onFieldEdit]);
  const setDescriptionTracked = useCallback((value: string): void => {
    onFieldEdit('description');
    setDescription(value);
  }, [onFieldEdit]);

  return {
    canManageCatalog, selectedResourceId, resourceVersion, versionNumber, baseVersion,
    versionOptions, currentStatus, name, description, resourceId, codingAgent, teamCode,
    scope, platformCode, tags, tagOptions, lifecycleStatus, publicationStatus, forkedFrom,
    isNew, isEditing, latestPublishedVersion, nextDraftVersion, publishVersion,
    maxPublishedMajor, releaseVersion, hasPublicationRequest, canEditCurrentDraft,
    canWithdrawPublication,
    publishDialogOpen, publishVariant,
    setName: setNameTracked, setDescription: setDescriptionTracked, setResourceId: handleResourceIdChange,
    setCodingAgent: (value) => { onFieldEdit('coding_agent'); setCodingAgent(value); },
    setTeamCode: (value) => { onFieldEdit('team_code'); setTeamCode(value); },
    setScope: handleScopeChange,
    setPlatformCode: (value) => { onFieldEdit('platform_code'); setPlatformCode(value); },
    setTags: (value) => { onFieldEdit('tags'); setTags(value); },
    setLifecycleStatus: (value) => { onFieldEdit('lifecycle_status'); setLifecycleStatus(value); },
    applySnapshot, loadVersion, beginEditDraft, startDraftFromPublished, startCreate,
    save: saveInternal, openPublishDialog, closePublishDialog, setPublishVariant, confirmPublish,
    saveFeedback,
  };
}
