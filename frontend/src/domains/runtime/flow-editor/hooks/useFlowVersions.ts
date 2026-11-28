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

import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { parse as parseYaml } from 'yaml';

import { message } from '@shared/index';
import { parseMajorMinor, DEFAULT_VERSION } from '@domains/catalog/lib';

import { fetchVersions, fetchFlowVersion, type FlowVersionApiEntry } from '../api';
import {
  emptyFlow,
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
  editorOwner?: string;
  flowId: string | undefined;
  isCreateMode: boolean;
  canManageCatalog: boolean;
  graphDirection: EdgeDirection;
  rememberLoadedVersion: (meta: FlowMetadata, nodes: FlowGraphNode[], version: string, yaml: string) => void;
  flowMeta: FlowMetadata;
  setFlowMeta: (updater: (prev: FlowMetadata) => FlowMetadata) => void;
  setRawFlowYaml: (value: string) => void;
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
  canWithdrawPublication: boolean;
  hasPublicationRequest: boolean;
  // handlers
  handleVersionSelect: (value: string, opts?: { keepEditing?: boolean; shouldApply?: () => boolean }) => Promise<boolean>;
  startDraftFromPublished: () => Promise<void>;
  beginEditDraft: () => Promise<void>;
  loadFlowVersions: (id: string, options?: LoadFlowVersionsOptions) => Promise<void>;
}

export interface LoadFlowVersionsOptions {
  shouldApply?: () => boolean;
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
    flowId, isCreateMode, canManageCatalog, graphDirection,
    flowMeta, setFlowMeta, setRawFlowYaml, setNodes, setSelectedNodeId,
    setIsEditing,
  } = deps;
  const { t } = useTranslation();
  const { rememberLoadedVersion } = deps;

  const [versionOptions, setVersionOptionsState] = useState<FlowVersionOption[]>([]);
  const [flowVersion, setFlowVersion] = useState<string>('0.1');
  const [baseVersion, setBaseVersion] = useState<string>('');
  const [currentStatus, setCurrentStatus] = useState<string>(isCreateMode ? 'draft' : '');
  const [resourceVersion, setResourceVersion] = useState<number>(0);
  const versionsRequestRef = useRef(0);
  const versionSelectionRequestRef = useRef(0);
  const versionSelectionOwner = deps.editorOwner ?? `${isCreateMode ? 'create' : 'route'}\u0000${flowId ?? ''}`;
  const versionSelectionOwnerRef = useRef(versionSelectionOwner);
  const mountedRef = useRef(true);
  versionSelectionOwnerRef.current = versionSelectionOwner;

  useEffect(() => {
    versionsRequestRef.current += 1;
    versionSelectionRequestRef.current += 1;
  }, [versionSelectionOwner]);

  useEffect(() => {
    mountedRef.current = true;
    return () => {
      mountedRef.current = false;
      versionsRequestRef.current += 1;
      versionSelectionRequestRef.current += 1;
    };
  }, []);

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
  // Отозвать можно только собственную незакрытую заявку: approved/publishing/published
  // уже ушли в пайплайн, их откатывает не автор.
  const canWithdrawPublication = canManageCatalog
    && !isCreateMode
    && !!flowMeta.flowId
    && !!flowVersion
    && currentStatus === 'draft'
    && publicationStatusValue === 'pending_approval';
  const canDeleteDraft = canManageCatalog
    && !isCreateMode
    && !!flowMeta.flowId
    && !!flowVersion
    && currentStatus === 'draft'
    && !hasPublicationRequest;

  const loadFlowVersions = useCallback(async (
    id: string,
    options: LoadFlowVersionsOptions = {},
  ): Promise<void> => {
    const requestOwner = versionSelectionOwner;
    if (
      !mountedRef.current
      || versionSelectionOwnerRef.current !== requestOwner
      || !(options.shouldApply?.() ?? true)
    ) {
      return;
    }
    const requestId = ++versionsRequestRef.current;
    const shouldApply = (): boolean => (
      mountedRef.current
      && requestId === versionsRequestRef.current
      && versionSelectionOwnerRef.current === requestOwner
      && (options.shouldApply?.() ?? true)
    );
    try {
      const versions = await fetchVersions(id);
      if (!shouldApply()) {
        return;
      }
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
      if (!shouldApply()) {
        return;
      }
      message.errorFrom(err, t('flowEditor.toastFailedLoadVersions'));
    }
  }, [t, versionSelectionOwner]);

  useEffect(() => {
    versionsRequestRef.current += 1;
    versionSelectionRequestRef.current += 1;
    return () => {
      versionsRequestRef.current += 1;
      versionSelectionRequestRef.current += 1;
    };
  }, [flowId, isCreateMode]);

  const handleVersionSelect = useCallback(async (
    value: string,
    opts: { keepEditing?: boolean; shouldApply?: () => boolean } = {},
  ): Promise<boolean> => {
    if (
      !mountedRef.current
      || versionSelectionOwnerRef.current !== versionSelectionOwner
      || !(opts.shouldApply?.() ?? true)
    ) {
      return false;
    }
    const requestId = ++versionSelectionRequestRef.current;
    const requestOwner = versionSelectionOwner;
    const shouldApply = (): boolean => (
      mountedRef.current
      && requestId === versionSelectionRequestRef.current
      && requestOwner === versionSelectionOwnerRef.current
      && (opts.shouldApply?.() ?? true)
    );
    const selected = versionOptions.find((option) => option.value === value);
    const targetFlowId = selected?.flowId || flowMeta.flowId;
    if (!targetFlowId) {
      return false;
    }
    try {
      const data = await fetchFlowVersion(targetFlowId, value);
      if (!shouldApply()) {
        return false;
      }
      // The graph parser tolerates malformed YAML by returning an empty graph.
      // A saved-version load must fail before replacing any part of the snapshot.
      if (data.flow_yaml) parseYaml(data.flow_yaml);
      const parsedNodes = parseFlowYaml(data.flow_yaml, data.start_node_id || '', graphDirection);
      if (!shouldApply()) {
        return false;
      }
      setRawFlowYaml(data.flow_yaml ?? '');
      const meta = flowResponseToMetaPatch(data, emptyFlow);
      setFlowMeta(() => meta);
      const hasVersion = Object.prototype.hasOwnProperty.call(data, 'version');
      const responseVersion = hasVersion ? String(data.version ?? '') : flowVersion;
      rememberLoadedVersion(meta, parsedNodes, responseVersion, data.flow_yaml ?? '');
      if (hasVersion) {
        setFlowVersion(responseVersion);
        setBaseVersion(responseVersion);
      }
      setCurrentStatus(data.status || '');
      setResourceVersion(data.resource_version ?? 0);
      setNodes(() => parsedNodes);
      setSelectedNodeId(parsedNodes[0]?.id ?? null);
      setIsEditing(Boolean(opts.keepEditing));
      return true;
    } catch (err) {
      if (!shouldApply()) {
        return false;
      }
      message.errorFrom(err, t('flowEditor.toastFailedLoadVersion'));
      return false;
    }
  }, [
    versionOptions, flowMeta.flowId, graphDirection, setFlowMeta, setRawFlowYaml, setNodes,
    setSelectedNodeId, setIsEditing, t, versionSelectionOwner, rememberLoadedVersion, flowVersion,
  ]);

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
    canWithdrawPublication,
    hasPublicationRequest,
    handleVersionSelect,
    startDraftFromPublished,
    beginEditDraft,
    loadFlowVersions,
  };
}
