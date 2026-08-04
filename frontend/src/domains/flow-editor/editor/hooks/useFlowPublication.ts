/**
 * useFlowPublication — срез публикации/депрекации/organization-conflict.
 *
 * Владеет publishDialogOpen/publishVariant; предоставляет saveFlow (POST с
 * idempotency через shared idempotencyHeader), confirmPublish, deleteCurrentDraft,
 * openPublishDialog. saveFlow проводит organization-conflict-чек для team-scope.
 *
 * Срез из useFlowEditor.js (lines 906-1046, 1161-1206, 1266-1196).
 */

import { useCallback, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import { Modal } from 'antd';

import {
  message,
  toRussianError,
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
  loadFlowVersions: (id: string) => Promise<void>;
  canDeleteDraft: boolean;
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
  }) => Promise<boolean>;
  confirmPublish: () => Promise<void>;
  openPublishDialog: () => void;
  deleteCurrentDraft: () => Promise<void>;
}

interface SaveFlowArgs {
  publish: boolean;
  release?: boolean;
  replacementConfirmed?: boolean;
  flowYamlOverride?: string;
}

export function useFlowPublication(deps: UseFlowPublicationDeps): UseFlowPublicationResult {
  const {
    flowId, isCreateMode, canManageCatalog, flowMeta, setFlowMeta,
    flowVersion, baseVersion, setFlowVersion, setBaseVersion,
    resourceVersion, setResourceVersion,
    currentStatus, setCurrentStatus,
    buildFlowYaml, setRawFlowYaml, loadFlowVersions,
  } = deps;

  const navigate = useNavigate();
  const [publishDialogOpen, setPublishDialogOpen] = useState<boolean>(false);
  const [publishVariant, setPublishVariant] = useState<'minor' | 'major'>('minor');

  const saveFlow = useCallback(async (opts: SaveFlowArgs): Promise<boolean> => {
    const { publish, release = false, replacementConfirmed = false, flowYamlOverride } = opts;
    if (!canManageCatalog) {
      message.error('Only ADMIN and FLOW_CONFIGURATOR can edit flows');
      return false;
    }
    const publication = (flowMeta.publicationStatus || '').toLowerCase();
    const isLockedAfterPublicationRequest = currentStatus === 'draft'
      && LOCKED_PUBLICATION_STATUSES.has(publication);
    if (!isCreateMode && isLockedAfterPublicationRequest) {
      message.error('Editing is locked after publication request');
      return false;
    }
    if (!flowMeta.flowId) {
      message.error('Flow ID is required');
      return false;
    }
    if (!flowMeta.title.trim()) {
      message.error('Name is required');
      return false;
    }
    if (!flowMeta.startNodeId.trim()) {
      message.error('Start node is required');
      return false;
    }
    if (!flowMeta.failureNodeId.trim()) {
      message.error('Failure node is required');
      return false;
    }
    if (!flowMeta.codingAgent.trim()) {
      message.error('coding_agent is required');
      return false;
    }
    const normalizedFlowId = flowMeta.flowId.trim();
    if (shouldCheckOrganizationConflictOnPublish({ publish, scope: flowMeta.scope, replacementConfirmed })) {
      try {
        const versions = await fetchVersions(normalizedFlowId);
        if (hasPublishedOrganizationConflict(versions)) {
          const confirmed = await new Promise<boolean>((resolve) => {
            Modal.confirm({
              title: 'Replace organization flow?',
              content: buildOrganizationReplacementConfirmText('flow', normalizedFlowId),
              okText: 'Publish anyway',
              cancelText: 'Cancel',
              onOk: () => resolve(true),
              onCancel: () => resolve(false),
            });
          });
          if (!confirmed) {
            return false;
          }
          return saveFlow({ publish, release, replacementConfirmed: true, flowYamlOverride });
        }
      } catch {
        // Save path below handles creation when no versions exist yet.
      }
    }
    const normalizedRouteFlowId = (flowId || '').trim();
    let effectiveVersion = normalizedFlowId === normalizedRouteFlowId ? (resourceVersion ?? 0) : 0;
    if (effectiveVersion === 0 && normalizedFlowId) {
      try {
        const versions = await fetchVersions(normalizedFlowId);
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
        // If flow does not exist yet, keep resource_version = 0 for first save.
      }
    }
    const flowYaml = flowYamlOverride !== undefined ? flowYamlOverride : buildFlowYaml();
    try {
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
      setFlowMeta((prev) => flowResponseToMetaPatch(response, prev));
      setFlowVersion(response.version || flowVersion);
      setCurrentStatus(response.status || currentStatus);
      setBaseVersion(response.version || baseVersion);
      setResourceVersion(response.resource_version ?? effectiveVersion);
      setRawFlowYaml(flowYaml);
      message.success(publish
        ? (response.scope === 'team' ? 'Published' : 'Publication requested')
        : 'Draft saved');
      const savedFlowId = response.flow_id || normalizedFlowId;
      if (savedFlowId) {
        void loadFlowVersions(savedFlowId);
      }
      // First-save in create-mode: переход на канонический URL.
      if (isCreateMode && savedFlowId) {
        navigate(`/flows/${encodeURIComponent(savedFlowId)}`, { replace: true });
      }
      return true;
    } catch (err) {
      message.error(toRussianError((err as { message?: string })?.message, (err as { message?: string })?.message || 'Failed to save Flow'));
      return false;
    }
  }, [
    canManageCatalog, flowMeta, isCreateMode, flowId, resourceVersion,
    baseVersion, flowVersion, buildFlowYaml, setFlowMeta, setFlowVersion,
    setCurrentStatus, currentStatus, setBaseVersion, setResourceVersion,
    setRawFlowYaml, loadFlowVersions, navigate,
  ]);

  const openPublishDialog = useCallback((): void => {
    setPublishVariant('minor');
    setPublishDialogOpen(true);
  }, []);

  const confirmPublish = useCallback(async (): Promise<void> => {
    const ok = await saveFlow({
      publish: true,
      release: publishVariant === 'major',
    });
    if (ok) {
      setPublishDialogOpen(false);
    }
  }, [saveFlow, publishVariant]);

  const deleteCurrentDraft = useCallback(async (): Promise<void> => {
    if (!deps.canDeleteDraft) {
      return;
    }
    Modal.confirm({
      title: 'Delete draft flow?',
      content: `Flow ${flowMeta.flowId}@${flowVersion} will be removed.`,
      okText: 'Delete',
      okButtonProps: { danger: true },
      cancelText: 'Cancel',
      onOk: async () => {
        const currentFlowId = flowMeta.flowId;
        try {
          await deleteDraftApi(currentFlowId, flowVersion);
          message.success('Draft deleted');
          navigate('/flows');
        } catch (err) {
          message.error(toRussianError((err as { message?: string })?.message, 'Failed to delete Flow draft'));
        }
      },
    });
  }, [deps.canDeleteDraft, flowMeta.flowId, flowVersion, navigate]);

  return {
    publishDialogOpen,
    setPublishDialogOpen,
    publishVariant,
    setPublishVariant,
    saveFlow,
    confirmPublish,
    openPublishDialog,
    deleteCurrentDraft,
  };
}
