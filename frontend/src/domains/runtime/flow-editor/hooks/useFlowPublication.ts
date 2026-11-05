/**
 * useFlowPublication — срез публикации/депрекации/organization-conflict.
 *
 * Владеет publishDialogOpen/publishVariant; предоставляет saveFlow (POST с
 * idempotency через shared idempotencyHeader), confirmPublish, deleteCurrentDraft,
 * openPublishDialog. saveFlow проводит organization-conflict-чек для team-scope.
 *
 * Срез из useFlowEditor.js (lines 906-1046, 1161-1206, 1266-1196).
 */

import { useCallback, useEffect, useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { useTranslation } from 'react-i18next';

import {
  ApiRequestError,
  message,
  toRussianError,
  useServerFeedback,
  type ServerFeedback,
} from '@shared/index';
import {
  parseMajorMinor,
  DEFAULT_VERSION,
  hasPublishedOrganizationConflict,
  buildOrganizationReplacementConfirmText,
  shouldCheckOrganizationConflictOnPublish,
} from '@domains/catalog/lib';

import { saveFlow as saveFlowApi, deleteDraft as deleteDraftApi, fetchVersions } from '../api';
import { flowResponseToMetaPatch } from '../api/flowApi';
import type {
  FlowMetadata,
} from '../../lib/types';

const LOCKED_PUBLICATION_STATUSES = new Set(['pending_approval', 'approved', 'publishing']);

export interface UseFlowPublicationDeps {
  editorOwner?: string;
  flowId: string | undefined;
  isCreateMode: boolean;
  canManageCatalog: boolean;
  flowMeta: FlowMetadata;
  setFlowMeta: (updater: (prev: FlowMetadata) => FlowMetadata) => void;
  flowVersion: string;
  baseVersion: string;
  setFlowVersion: (value: string) => void;
  setBaseVersion: (value: string) => void;
  resourceVersion: number;
  setResourceVersion: (value: number) => void;
  currentStatus: string;
  setCurrentStatus: (value: string) => void;
  buildFlowYaml: () => string;
  setRawFlowYaml: (value: string) => void;
  loadFlowVersions: (id: string, options?: { shouldApply?: () => boolean }) => Promise<void>;
  canDeleteDraft: boolean;
  validateBeforeSave?: (yaml: string) => Promise<boolean>;
}

export interface UseFlowPublicationResult {
  publishDialogOpen: boolean;
  setPublishDialogOpen: (open: boolean) => void;
  publishVariant: 'minor' | 'major';
  setPublishVariant: (variant: 'minor' | 'major') => void;
  saveFlow: (opts: {
    publish: boolean;
    release?: boolean;
    replacementConfirmed?: boolean;
    /** Опубликовать YAML прямо из текстового редактора, минуя buildFlowYaml().
     *  Порт flowYamlOverride из frontend/src/hooks/useFlowEditor.js:954,968,1067. */
    flowYamlOverride?: string;
    /** Apply response-driven UI state only while the initiating editor context owns it. */
    shouldApplyResult?: () => boolean;
    /** Finalize draft fields and UI only if the saved snapshot is still the current draft. */
    shouldFinalizeResult?: () => boolean;
    /** Keep the post-save versions refresh owned for the current route lifetime. */
    shouldApplyVersionsResult?: () => boolean;
    /** Optional owner-controlled boundary for committing response state atomically. */
    applyResultState?: (apply: () => void) => void;
  }) => Promise<boolean>;
  confirmPublish: () => Promise<void>;
  openPublishDialog: () => void;
  deleteCurrentDraft: () => Promise<void>;
  /** Персистентная обратная связь save/publish/delete (сводка + поля). */
  saveFeedback: ServerFeedback;
}

interface SaveFlowArgs {
  publish: boolean;
  release?: boolean;
  replacementConfirmed?: boolean;
  flowYamlOverride?: string;
  shouldApplyResult?: () => boolean;
  shouldFinalizeResult?: () => boolean;
  shouldApplyVersionsResult?: () => boolean;
  applyResultState?: (apply: () => void) => void;
}

export function useFlowPublication(deps: UseFlowPublicationDeps): UseFlowPublicationResult {
  const confirmDialog = usePermissionModal(deps.canManageCatalog).confirm;
  const {
    flowId, isCreateMode, canManageCatalog, flowMeta, setFlowMeta,
    flowVersion, baseVersion, setFlowVersion, setBaseVersion,
    resourceVersion, setResourceVersion,
    currentStatus, setCurrentStatus,
    buildFlowYaml, setRawFlowYaml, loadFlowVersions,
  } = deps;

  const navigate = useNavigate();
  const { t } = useTranslation();
  const [publishDialogOpen, setPublishDialogOpen] = useState<boolean>(false);
  // Персистентная диагностика save/publish/delete: сводка + поля, ownership
  // против late-ответов (контракт — docs/architecture/api-errors.md).
  const saveFeedback = useServerFeedback();
  const { begin: feedbackBegin, fail: feedbackFail, clear: feedbackClear } = saveFeedback;
  const [publishVariant, setPublishVariant] = useState<'minor' | 'major'>('minor');
  const publicationOwner = deps.editorOwner ?? `${isCreateMode ? 'create' : 'route'}\u0000${flowId ?? ''}`;
  const authorityRef = useRef({ owner: publicationOwner, allowed: canManageCatalog, epoch: 0 });
  if (authorityRef.current.owner !== publicationOwner || authorityRef.current.allowed !== canManageCatalog) {
    authorityRef.current = { owner: publicationOwner, allowed: canManageCatalog, epoch: authorityRef.current.epoch + 1 };
  }
  const authorityEpoch = authorityRef.current.epoch;
  const publicationOwnerRef = useRef(publicationOwner);
  const publicationMountedRef = useRef(true);
  const publishRequestRef = useRef(0);
  const deleteRequestRef = useRef(0);
  const deleteConfirmationRef = useRef<{ destroy?: () => void } | null>(null);
  const logicalFlowId = flowMeta.flowId.trim();
  const logicalFlowIdRef = useRef(logicalFlowId);
  publicationOwnerRef.current = publicationOwner;
  logicalFlowIdRef.current = logicalFlowId;

  useEffect(() => {
    publicationMountedRef.current = true;
    return () => {
      publicationMountedRef.current = false;
      publishRequestRef.current += 1;
      deleteRequestRef.current += 1;
      deleteConfirmationRef.current?.destroy?.();
      deleteConfirmationRef.current = null;
    };
  }, []);

  useEffect(() => {
    feedbackClear();
    publishRequestRef.current += 1;
    deleteRequestRef.current += 1;
    setPublishDialogOpen(false);
    deleteConfirmationRef.current?.destroy?.();
    deleteConfirmationRef.current = null;
  }, [publicationOwner, authorityEpoch, feedbackClear]);

  const saveFlow = useCallback(async (opts: SaveFlowArgs): Promise<boolean> => {
    const {
      publish,
      release = false,
      replacementConfirmed = false,
      flowYamlOverride,
      shouldApplyResult,
      shouldFinalizeResult,
      shouldApplyVersionsResult,
      applyResultState,
    } = opts;
    const requestOwner = publicationOwner;
    const requestLogicalFlowId = logicalFlowId;
    const ownsSave = (): boolean => (
      publicationMountedRef.current
      && authorityRef.current.epoch === authorityEpoch
      && publicationOwnerRef.current === requestOwner
      && logicalFlowIdRef.current === requestLogicalFlowId
      && (shouldApplyResult?.() ?? true)
    );
    if (!ownsSave()) {
      return false;
    }
    if (!canManageCatalog) {
      message.error(t('flowEditor.toastOnlyAdminCanEdit'));
      return false;
    }
    const publication = (flowMeta.publicationStatus || '').toLowerCase();
    const isLockedAfterPublicationRequest = currentStatus === 'draft'
      && LOCKED_PUBLICATION_STATUSES.has(publication);
    if (!isCreateMode && isLockedAfterPublicationRequest) {
      message.error(t('flowEditor.toastEditingLocked'));
      return false;
    }
    if (!flowMeta.flowId) {
      message.error(t('flowEditor.toastFlowIdRequired'));
      return false;
    }
    if (!flowMeta.title.trim()) {
      message.error(t('flowEditor.toastNameRequired'));
      return false;
    }
    if (!flowMeta.startNodeId.trim()) {
      message.error(t('flowEditor.toastStartNodeRequired'));
      return false;
    }
    if (!flowMeta.failureNodeId.trim()) {
      message.error(t('flowEditor.toastFailureNodeRequired'));
      return false;
    }
    if (!flowMeta.codingAgent.trim()) {
      message.error(t('flowEditor.toastCodingAgentRequired'));
      return false;
    }
    const normalizedFlowId = requestLogicalFlowId;
    if (shouldCheckOrganizationConflictOnPublish({ publish, scope: flowMeta.scope, replacementConfirmed })) {
      let hasOrganizationConflict = false;
      try {
        const versions = await fetchVersions(normalizedFlowId);
        if (!ownsSave()) {
          return false;
        }
        hasOrganizationConflict = hasPublishedOrganizationConflict(versions);
      } catch {
        if (!ownsSave()) {
          return false;
        }
        // Save path below handles creation when no versions exist yet.
      }
      if (hasOrganizationConflict) {
        if (!ownsSave()) {
          return false;
        }
        const confirmed = await new Promise<boolean>((resolve) => {
          let settled = false;
          let ownershipTimer: ReturnType<typeof setInterval> | undefined;
          const settle = (value: boolean): void => {
            if (settled) return;
            settled = true;
            if (ownershipTimer !== undefined) {
              clearInterval(ownershipTimer);
            }
            resolve(value);
          };
          const confirmation = confirmDialog({
            title: t('flowEditor.modalReplaceOrgTitle'),
            content: buildOrganizationReplacementConfirmText('flow', normalizedFlowId),
            okText: t('flowEditor.modalPublishAnyway'),
            cancelText: t('common.cancel'),
            onOk: () => settle(true),
            onCancel: () => settle(false),
          });
          const destroyConfirmation = confirmation?.destroy;
          if (!settled) {
            ownershipTimer = setInterval(() => {
              if (!ownsSave()) {
                destroyConfirmation?.();
                settle(false);
              }
            }, 50);
          }
        });
        if (!ownsSave() || !confirmed) {
          return false;
        }
        return saveFlow({
          publish,
          release,
          replacementConfirmed: true,
          flowYamlOverride,
          shouldApplyResult,
          shouldFinalizeResult,
          shouldApplyVersionsResult,
          applyResultState,
        });
      }
    }
    const normalizedRouteFlowId = (flowId || '').trim();
    let effectiveVersion = normalizedFlowId === normalizedRouteFlowId ? (resourceVersion ?? 0) : 0;
    if (effectiveVersion === 0 && normalizedFlowId) {
      try {
        const versions = await fetchVersions(normalizedFlowId);
        if (!ownsSave()) {
          return false;
        }
        const baseMajor = parseMajorMinor(baseVersion || flowVersion || DEFAULT_VERSION).major;
        const matchingDraft = versions.find((item) => {
          if (item.status !== 'draft') return false;
          const parsed = parseMajorMinor(item.version);
          return parsed.valid && parsed.major === baseMajor;
        });
        if (matchingDraft) {
          effectiveVersion = matchingDraft.resource_version ?? 0;
        }
      } catch {
        if (!ownsSave()) {
          return false;
        }
        // If flow does not exist yet, keep resource_version = 0 for first save.
      }
    }
    if (!ownsSave()) {
      return false;
    }
    const flowYaml = flowYamlOverride !== undefined ? flowYamlOverride : buildFlowYaml();
    const feedbackToken = feedbackBegin();
    try {
      if (deps.validateBeforeSave && !await deps.validateBeforeSave(flowYaml)) return false;
      if (!ownsSave()) {
        return false;
      }
      const response = await saveFlowApi(normalizedFlowId, {
        flow_id: normalizedFlowId,
        coding_agent: flowMeta.codingAgent,
        team_code: flowMeta.teamCode?.trim(),
        platform_code: flowMeta.platformCode,
        tags: flowMeta.tags || [],
        flow_kind: flowMeta.flowKind,
        risk_level: flowMeta.riskLevel,
        scope: flowMeta.scope,
        lifecycle_status: flowMeta.lifecycleStatus,
        forked_from: flowMeta.forkedFrom || undefined,
        flow_yaml: flowYaml,
        publish,
        release,
        base_version: baseVersion || undefined,
        resource_version: effectiveVersion,
      });
      if (!ownsSave()) {
        return false;
      }
      feedbackClear();
      const shouldFinalize = shouldFinalizeResult?.() ?? true;
      const applyResponseState = (): void => {
        const hasResponseField = (key: keyof typeof response): boolean => (
          Object.prototype.hasOwnProperty.call(response, key)
        );
        const responseVersion = hasResponseField('version') ? String(response.version ?? '') : flowVersion;
        const responseStatus = hasResponseField('status') ? String(response.status ?? '') : currentStatus;
        const responseResourceVersion = hasResponseField('resource_version')
          ? (Number.isFinite(Number(response.resource_version)) ? Number(response.resource_version) : 0)
          : effectiveVersion;
        setFlowVersion(responseVersion);
        setCurrentStatus(responseStatus);
        setBaseVersion(hasResponseField('version') ? responseVersion : baseVersion);
        setResourceVersion(responseResourceVersion);
        setRawFlowYaml(flowYaml);
        if (shouldFinalize) {
          setFlowMeta((prev) => flowResponseToMetaPatch(response, prev));
        }
      };
      if (applyResultState) {
        applyResultState(applyResponseState);
      } else {
        applyResponseState();
      }
      if (!shouldFinalize) {
        return true;
      }
      message.success(publish
        ? (response.scope === 'team' ? t('flowEditor.toastPublished') : t('flowEditor.toastPublicationRequested'))
        : t('flowEditor.toastDraftSaved'));
      const savedFlowId = response.flow_id || normalizedFlowId;
      if (savedFlowId) {
        void loadFlowVersions(savedFlowId, {
          shouldApply: shouldApplyVersionsResult ?? shouldApplyResult,
        });
      }
      // First-save in create-mode: переход на канонический URL.
      if (isCreateMode && savedFlowId) {
        navigate(`/flows/${encodeURIComponent(savedFlowId)}`, { replace: true });
      }
      return true;
    } catch (err) {
      if (!ownsSave()) {
        return false;
      }
      // черновик (YAML/meta) не трогается; причина остаётся в сводке до след. попытки
      feedbackFail(feedbackToken, err);
      // Бэкенд отдаёт все ошибки графа списком (error.details.errors) — errorFrom
      // рендерит и локализует их разом; единственная ошибка — прежний тост.
      const apiErrors = err instanceof ApiRequestError ? err.errors : [];
      if (apiErrors.length > 1) {
        message.errorFrom(err, t('flowEditor.toastFailedSaveFlow'));
      } else {
        message.error(toRussianError((err as { message?: string })?.message, (err as { message?: string })?.message || t('flowEditor.toastFailedSaveFlow')));
      }
      return false;
    }
  }, [
    canManageCatalog, flowMeta, isCreateMode, flowId, resourceVersion,
    baseVersion, flowVersion, buildFlowYaml, setFlowMeta, setFlowVersion,
    setCurrentStatus, currentStatus, setBaseVersion, setResourceVersion,
    setRawFlowYaml, loadFlowVersions, navigate, t,
    publicationOwner, authorityEpoch, confirmDialog,
    logicalFlowId, deps.validateBeforeSave,
    feedbackBegin, feedbackFail, feedbackClear,
  ]);

  const updatePublishDialogOpen = useCallback((open: boolean): void => {
    if (!open) {
      publishRequestRef.current += 1;
    }
    setPublishDialogOpen(open);
  }, []);

  const openPublishDialog = useCallback((): void => {
    setPublishVariant('minor');
    setPublishDialogOpen(true);
  }, []);

  const confirmPublish = useCallback(async (): Promise<void> => {
    const requestId = ++publishRequestRef.current;
    const requestOwner = publicationOwner;
    const ownsPublish = (): boolean => (
      publicationMountedRef.current
      && authorityRef.current.epoch === authorityEpoch
      && publicationOwnerRef.current === requestOwner
      && publishRequestRef.current === requestId
    );
    const ok = await saveFlow({
      publish: true,
      release: publishVariant === 'major',
      shouldApplyResult: ownsPublish,
      shouldApplyVersionsResult: ownsPublish,
    });
    if (ok && ownsPublish()) {
      setPublishDialogOpen(false);
    }
  }, [publicationOwner, authorityEpoch, saveFlow, publishVariant]);

  const deleteCurrentDraft = useCallback(async (): Promise<void> => {
    if (!deps.canDeleteDraft) {
      return;
    }
    const requestId = ++deleteRequestRef.current;
    const requestOwner = publicationOwner;
    const ownsDelete = (): boolean => (
      publicationMountedRef.current
      && authorityRef.current.epoch === authorityEpoch
      && publicationOwnerRef.current === requestOwner
      && deleteRequestRef.current === requestId
    );
    deleteConfirmationRef.current?.destroy?.();
    deleteConfirmationRef.current = confirmDialog({
      title: t('flowEditor.modalDeleteDraftTitle'),
      content: t('flowEditor.modalDeleteDraftContent', { flowId: flowMeta.flowId, version: flowVersion }),
      okText: t('common.delete'),
      okButtonProps: { danger: true },
      cancelText: t('common.cancel'),
      onOk: async () => {
        if (!ownsDelete()) {
          return;
        }
        const currentFlowId = flowMeta.flowId;
        const feedbackToken = feedbackBegin();
        try {
          await deleteDraftApi(currentFlowId, flowVersion);
          if (!ownsDelete()) {
            return;
          }
          feedbackClear();
          message.success(t('flowEditor.toastDraftDeleted'));
          navigate('/flows');
        } catch (err) {
          if (!ownsDelete()) {
            return;
          }
          feedbackFail(feedbackToken, err);
          message.error(toRussianError((err as { message?: string })?.message, t('flowEditor.toastFailedDeleteDraft')));
        }
      },
    });
  }, [deps.canDeleteDraft, flowMeta.flowId, flowVersion, navigate, publicationOwner, authorityEpoch, confirmDialog, t,
    feedbackBegin, feedbackFail, feedbackClear]);

  return {
    publishDialogOpen,
    setPublishDialogOpen: updatePublishDialogOpen,
    publishVariant,
    setPublishVariant,
    saveFlow,
    confirmPublish,
    openPublishDialog,
    deleteCurrentDraft,
    saveFeedback,
  };
}
