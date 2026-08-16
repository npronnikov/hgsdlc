/**
 * useFlowVersions — срез версии/draft/publish.
 *
 * Владеет versionOptions/flowVersion/baseVersion/currentStatus/resourceVersion,
 * выводит labels (publishLabel/releaseLabel/nextDraftVersion/latestPublishedVersion/
 * draftForMajor/canEditCurrentDraft/canDeleteDraft), предоставляет handleVersionSelect /
 * startDraftFromPublished / beginEditDraft / openPublishDialog.
 *
 * Срез из useFlowEditor.js (lines 109-150, 558-681, 1134-1164, 131-150).
 */

import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';

import { message } from '@shared/index';
import { parseMajorMinor, DEFAULT_VERSION } from '@domains/catalog/lib';

import { fetchVersions, fetchFlowVersion, type FlowVersionApiEntry } from '../api';
import {
  getLatestVersion,
  getMaxPublishedMajor,
  getMaxPublishedMinorForMajor,
  getDraftForMajor,
  type VersionEntry,
} from '../model';
import { parseFlowYaml } from '../../lib';
import type {
  EdgeDirection,
  FlowGraphNode,
  FlowVersionOption,
  FlowMetadata,
} from '../../lib/types';
import { flowResponseToMetaPatch } from '../api/flowApi';

const LOCKED_PUBLICATION_STATUSES = new Set(['pending_approval', 'approved', 'publishing']);

export interface UseFlowVersionsDeps {
  flowId: string | undefined;
  isCreateMode: boolean;
  canManageCatalog: boolean;
  graphDirection: EdgeDirection;
  flowMeta: FlowMetadata;
  setFlowMeta: (updater: (prev: FlowMetadata) => FlowMetadata) => void;
  setNodes: (updater: (prev: FlowGraphNode[]) => FlowGraphNode[]) => void;
  setSelectedNodeId: (id: string | null) => void;
  isEditing: boolean;
  setIsEditing: (value: boolean) => void;
}

export interface UseFlowVersionsResult {
  versionOptions: FlowVersionOption[];
  setVersionOptions: (updater: (prev: FlowVersionOption[]) => FlowVersionOption[]) => void;
  flowVersion: string;
  setFlowVersion: (value: string) => void;
  baseVersion: string;
  setBaseVersion: (value: string) => void;
  currentStatus: string;
  setCurrentStatus: (value: string) => void;
  resourceVersion: number;
  setResourceVersion: (value: number) => void;
  // derived labels
  latestPublishedVersion: string;
  nextDraftVersion: string;
  draftForMajor: VersionEntry | undefined;
  publishVersion: string;
  publishLabel: string;
  releaseLabel: string;
  flowVersionLabel: string;
  canEditCurrentDraft: boolean;
  canDeleteDraft: boolean;
  hasPublicationRequest: boolean;
  // handlers
  handleVersionSelect: (value: string, opts?: { keepEditing?: boolean }) => Promise<boolean>;
  startDraftFromPublished: () => Promise<void>;
  beginEditDraft: () => Promise<void>;
  loadFlowVersions: (id: string) => Promise<void>;
}

function toVersionEntries(options: ReadonlyArray<FlowVersionOption>): VersionEntry[] {
  return options.map((option) => ({
    value: option.value,
    status: option.status,
    resourceVersion: option.resourceVersion,
    scope: option.scope,
    flowId: option.flowId,
  }));
}

export function useFlowVersions(deps: UseFlowVersionsDeps): UseFlowVersionsResult {
  const {
    isCreateMode, canManageCatalog, graphDirection,
    flowMeta, setFlowMeta, setNodes, setSelectedNodeId,
    setIsEditing,
  } = deps;
  const { t } = useTranslation();

  const [versionOptions, setVersionOptionsState] = useState<FlowVersionOption[]>([]);
  const [flowVersion, setFlowVersion] = useState<string>('0.1');
  const [baseVersion, setBaseVersion] = useState<string>('');
  const [currentStatus, setCurrentStatus] = useState<string>(isCreateMode ? 'draft' : '');
  const [resourceVersion, setResourceVersion] = useState<number>(0);

  const setVersionOptions = (updater: (prev: FlowVersionOption[]) => FlowVersionOption[]): void => {
    setVersionOptionsState(updater);
  };

  const versionEntries = toVersionEntries(versionOptions);
  const latestPublishedVersion = getLatestVersion(versionEntries, 'published');
  const currentParsed = parseMajorMinor(flowVersion || baseVersion || latestPublishedVersion || DEFAULT_VERSION);
  const currentMajor = currentParsed.valid ? currentParsed.major : parseMajorMinor(DEFAULT_VERSION).major;
  const maxMinorForMajor = getMaxPublishedMinorForMajor(versionEntries, currentMajor);
  const nextDraftVersion = maxMinorForMajor !== null
    ? `${currentMajor}.${maxMinorForMajor + 1}`
    : (currentMajor === parseMajorMinor(DEFAULT_VERSION).major && !latestPublishedVersion
      ? DEFAULT_VERSION
      : `${currentMajor}.0`);
  const draftForMajor = getDraftForMajor(versionEntries, currentMajor);
  const publishVersion = draftForMajor ? draftForMajor.value : nextDraftVersion;
  const publishLabel = t('flowEditor.publishVersionLabel', { version: publishVersion });
  const maxPublishedMajor = getMaxPublishedMajor(versionEntries);
  const releaseMajor = maxPublishedMajor === null ? 1 : maxPublishedMajor + 1;
  const releaseVersion = `${releaseMajor}.0`;
  const releaseLabel = t('flowEditor.releaseVersionLabel', { version: releaseVersion });
  const flowVersionLabel = currentStatus === 'draft' || isCreateMode
    ? 'draft'
    : (flowVersion || '0.0.0');

  const publicationStatusValue = (flowMeta.publicationStatus || '').toLowerCase();
  const hasPublicationRequest = currentStatus === 'draft'
    && LOCKED_PUBLICATION_STATUSES.has(publicationStatusValue);
  const canEditCurrentDraft = canManageCatalog && currentStatus === 'draft' && !hasPublicationRequest;
  const canDeleteDraft = canManageCatalog
    && !isCreateMode
    && !!flowMeta.flowId
    && !!flowVersion
    && currentStatus === 'draft'
    && !hasPublicationRequest;

  const loadFlowVersions = useCallback(async (id: string): Promise<void> => {
    try {
      const versions = await fetchVersions(id);
      const mapped: FlowVersionOption[] = versions.map((item: FlowVersionApiEntry) => ({
        label: `v${item.version} · ${item.status}`,
        value: item.version,
        status: item.status,
        scope: item.scope || 'organization',
        flowId: item.flow_id,
        resourceVersion: item.resource_version,
      }));
      setVersionOptionsState(mapped);
    } catch (err) {
      message.errorFrom(err, t('flowEditor.toastFailedLoadVersions'));
    }
  }, [t]);

  const handleVersionSelect = useCallback(async (
    value: string,
    opts: { keepEditing?: boolean } = {},
  ): Promise<boolean> => {
    const selected = versionOptions.find((option) => option.value === value);
    const targetFlowId = selected?.flowId || flowMeta.flowId;
    if (!targetFlowId) {
      return false;
    }
    try {
      const data = await fetchFlowVersion(targetFlowId, value);
      const parsedNodes = parseFlowYaml(data.flow_yaml, data.start_node_id || '', graphDirection);
      setFlowMeta((prev) => flowResponseToMetaPatch(data, prev));
      setFlowVersion(data.version || value);
      setBaseVersion(data.version || value);
      setCurrentStatus(data.status || '');
      setResourceVersion(data.resource_version ?? 0);
      setNodes(() => parsedNodes);
      setSelectedNodeId(parsedNodes[0]?.id ?? null);
      setIsEditing(Boolean(opts.keepEditing));
      return true;
    } catch (err) {
      message.errorFrom(err, t('flowEditor.toastFailedLoadVersion'));
      return false;
    }
  }, [versionOptions, flowMeta.flowId, graphDirection, setFlowMeta, setNodes, setSelectedNodeId, setIsEditing, t]);

  const startDraftFromPublished = useCallback(async (): Promise<void> => {
    if (!canManageCatalog) {
      return;
    }
    if (!latestPublishedVersion) {
      message.error(t('flowEditor.toastNeedPublishedFlow'));
      return;
    }
    const sourceVersion = latestPublishedVersion;
    const sourceId = flowMeta.flowId;
    if (sourceId && sourceVersion) {
      setFlowMeta((prev) => ({ ...prev, forkedFrom: `${sourceId}@${sourceVersion}` }));
    }
    setBaseVersion(sourceVersion);
    setCurrentStatus('draft');
    setFlowMeta((prev) => ({ ...prev, publicationStatus: 'draft' }));
    setSelectedNodeId(null);
    setIsEditing(true);
    if (draftForMajor) {
      // Перезагружаем существующий драфт с сервера (как v1 — handleVersionSelect),
      // иначе сохранились бы ноды текущей (опубликованной) версии с resource_version
      // драфта -> молчаливый перезапись драфта (потеря данных).
      await handleVersionSelect(draftForMajor.value, { keepEditing: true });
      return;
    }
    setResourceVersion(0);
    setFlowVersion(nextDraftVersion);
  }, [
    canManageCatalog, latestPublishedVersion, flowMeta.flowId, draftForMajor,
    nextDraftVersion, handleVersionSelect, setFlowMeta, setSelectedNodeId, setIsEditing,
    setBaseVersion, setCurrentStatus, setResourceVersion, setFlowVersion, t,
  ]);

  const beginEditDraft = useCallback(async (): Promise<void> => {
    if (!canManageCatalog || currentStatus !== 'draft') {
      return;
    }
    if (!canEditCurrentDraft) {
      return;
    }
    const draftVersion = (flowVersion || '').trim();
    const targetFlowId = flowMeta.flowId;
    if (!targetFlowId || !draftVersion) {
      setIsEditing(true);
      return;
    }
    const refreshed = await handleVersionSelect(draftVersion, { keepEditing: true });
    if (!refreshed) {
      return;
    }
    setIsEditing(true);
  }, [canManageCatalog, currentStatus, canEditCurrentDraft, flowVersion, flowMeta.flowId, handleVersionSelect, setIsEditing]);

  // Сброс при create-mode
  useEffect(() => {
    if (isCreateMode) {
      setFlowVersion('0.1');
      setBaseVersion('0.1');
      setCurrentStatus('draft');
      setResourceVersion(0);
      setVersionOptionsState([]);
    }
  }, [isCreateMode]);

  return {
    versionOptions,
    setVersionOptions,
    flowVersion,
    setFlowVersion,
    baseVersion,
    setBaseVersion,
    currentStatus,
    setCurrentStatus,
    resourceVersion,
    setResourceVersion,
    latestPublishedVersion,
    nextDraftVersion,
    draftForMajor,
    publishVersion,
    publishLabel,
    releaseLabel,
    flowVersionLabel,
    canEditCurrentDraft,
    canDeleteDraft,
    hasPublicationRequest,
    handleVersionSelect,
    startDraftFromPublished,
    beginEditDraft,
    loadFlowVersions,
  };
}
