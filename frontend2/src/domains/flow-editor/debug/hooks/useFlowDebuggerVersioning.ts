/**
 * useFlowDebuggerVersioning — чистая производная версий/публикации flow-debugger'а:
 * draft-версия, publish/release-лейблы, publication-request-флаг, run-status-флаги.
 *
 * Вынесено из useFlowDebugger (05-decision §2.1/R1). Чистые мемо от rawVersions + run —
 * без эффектов; поведение 1:1 с исходником.
 */
import { useMemo } from 'react';
import { ACTIVE_RUN_STATUSES } from '@shared/index';
import {
  buildRetryableErrorCodeSet,
  normalizeRetryableErrorCode,
} from '@shared/lib/retryableNodeErrorCodes';
import { DEFAULT_VERSION, parseMajorMinor } from '@domains/catalog/lib';
import {
  getDraftForMajor,
  getLatestVersion,
  getMaxPublishedMajor,
  getMaxPublishedMinorForMajor,
} from '../../editor/model/versionAggregations';
import type { RunLike } from './useRunPolling';
import {
  type DraftVersion,
  isDraftVersion,
  toVersionOption,
} from './flowDebuggerHelpers';

type RawVersionEntry = {
  version: string;
  status: string;
  canonical_name?: string;
  publication_status?: string;
  saved_at?: string;
  created_at?: string;
};

export interface FlowDebuggerVersioningInput {
  rawVersions: RawVersionEntry[];
  run: RunLike | null;
}

export interface FlowDebuggerVersioningResult {
  draftVersion: DraftVersion | undefined;
  hasDraft: boolean;
  versions: ReturnType<typeof toVersionOption>[];
  hasPublicationRequest: boolean;
  publishLabel: string;
  releaseLabel: string;
  runIsActive: boolean;
  runCompleted: boolean;
  runFailed: boolean;
}

export function useFlowDebuggerVersioning(
  input: FlowDebuggerVersioningInput,
): FlowDebuggerVersioningResult {
  const { rawVersions, run } = input;

  const draftVersion = useMemo<DraftVersion | undefined>(() => {
    const found = rawVersions.find(isDraftVersion);
    if (!found) return undefined;
    return {
      version: found.version,
      canonical_name: found.canonical_name,
      publication_status: found.publication_status,
    };
  }, [rawVersions]);
  const hasDraft = !!draftVersion;

  const versions = useMemo(() => rawVersions.map(toVersionOption), [rawVersions]);
  const latestPublishedVersion = getLatestVersion(versions, 'published');
  const currentParsed = parseMajorMinor(draftVersion?.version || latestPublishedVersion || DEFAULT_VERSION);
  const currentMajor = currentParsed.valid ? currentParsed.major : parseMajorMinor(DEFAULT_VERSION).major;
  const maxMinorForMajor = getMaxPublishedMinorForMajor(versions, currentMajor);
  const nextDraftVersion = maxMinorForMajor !== null
    ? `${currentMajor}.${maxMinorForMajor + 1}`
    : (currentMajor === parseMajorMinor(DEFAULT_VERSION).major && !latestPublishedVersion
      ? DEFAULT_VERSION
      : `${currentMajor}.0`);
  const draftForMajor = getDraftForMajor(versions, currentMajor);
  const publishVersion = draftForMajor ? draftForMajor.value : nextDraftVersion;
  const publishLabel = `Publish version -> ${publishVersion}`;
  const maxPublishedMajor = getMaxPublishedMajor(versions);
  const releaseMajor = maxPublishedMajor === null ? 1 : maxPublishedMajor + 1;
  const releaseVersion = `${releaseMajor}.0`;
  const releaseLabel = `Breaking update (major) -> ${releaseVersion}`;

  const draftPublicationStatus = String(draftVersion?.publication_status || '').toLowerCase();
  const hasPublicationRequest = ['pending_approval', 'approved', 'publishing', 'published'].includes(draftPublicationStatus);
  const runIsActive = !!run && (ACTIVE_RUN_STATUSES as readonly string[]).includes(String(run.status || ''));
  const runCompleted = run?.status === 'completed';
  const retryableNodeErrorCodes = useMemo(
    () => buildRetryableErrorCodeSet(run?.retryable_node_error_codes),
    [run?.retryable_node_error_codes],
  );
  const runFailed = !!run
    && run.status === 'failed'
    && retryableNodeErrorCodes.has(normalizeRetryableErrorCode(run.error_code));

  return {
    draftVersion,
    hasDraft,
    versions,
    hasPublicationRequest,
    publishLabel,
    releaseLabel,
    runIsActive,
    runCompleted,
    runFailed,
  };
}
