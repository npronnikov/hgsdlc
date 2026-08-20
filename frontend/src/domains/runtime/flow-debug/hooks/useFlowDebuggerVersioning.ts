/**
 * useFlowDebuggerVersioning — чистая производная версий/публикации flow-debugger'а:
 * draft-версия, publish/release-лейблы, publication-request-флаг, run-status-флаги.
 *
 * Вынесено из useFlowDebugger (05-decision §2.1/R1). Чистые мемо от rawVersions + run —
 * без эффектов; поведение 1:1 с исходником.
 */
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { isRunActive } from '@shared/index';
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
} from '@domains/runtime/flow-editor';
import type { PolledRunLike as RunLike } from '@domains/runtime/run-detail';
import {
  type DraftVersion,
  isDraftVersion,
  toVersionOption,
} from './flowDebuggerHelpers';

export type RawVersionEntry = {
  version: string;
  status: string;
  canonical_name?: string;
  publication_status?: string;
  saved_at?: string;
  created_at?: string;
  resource_version?: number;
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
  runFailedNonRetryable: boolean;
}

export function useFlowDebuggerVersioning(
  input: FlowDebuggerVersioningInput,
): FlowDebuggerVersioningResult {
  const { t } = useTranslation();
  const { rawVersions, run } = input;

  const draftVersion = useMemo<DraftVersion | undefined>(() => {
    const found = rawVersions.find(isDraftVersion);
    if (!found) return undefined;
    return {
      version: found.version,
      canonical_name: found.canonical_name,
      publication_status: found.publication_status,
      saved_at: found.saved_at,
      resource_version: found.resource_version,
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
  const publishLabel = t('flowEditor.publishVersionLabel', { version: publishVersion });
  const maxPublishedMajor = getMaxPublishedMajor(versions);
  const releaseMajor = maxPublishedMajor === null ? 1 : maxPublishedMajor + 1;
  const releaseVersion = `${releaseMajor}.0`;
  const releaseLabel = t('flowEditor.releaseVersionLabel', { version: releaseVersion });

  const draftPublicationStatus = String(draftVersion?.publication_status || '').toLowerCase();
  const hasPublicationRequest = ['pending_approval', 'approved', 'publishing', 'published'].includes(draftPublicationStatus);
  const runIsActive = !!run && isRunActive(String(run.status || ''));
  const runCompleted = run?.status === 'completed';
  const retryableNodeErrorCodes = useMemo(
    () => buildRetryableErrorCodeSet(run?.retryable_node_error_codes),
    [run?.retryable_node_error_codes],
  );
  const runFailedStatus = !!run && run.status === 'failed';
  const runFailed = runFailedStatus
    && retryableNodeErrorCodes.has(normalizeRetryableErrorCode(run.error_code));
  const runFailedNonRetryable = runFailedStatus
    && !retryableNodeErrorCodes.has(normalizeRetryableErrorCode(run.error_code));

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
    runFailedNonRetryable,
  };
}
