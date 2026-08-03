/**
 * useSystemCleanup — state hook для SystemCleanupSection.
 */

import { useCallback, useState } from 'react';
import dayjs, { type Dayjs } from 'dayjs';
import { message } from '@shared/index';
import { purgeRuns } from '../api';
import type { PurgePreview } from '../model';

export interface UseSystemCleanupResult {
  purgeCutoff: Dayjs | null;
  setPurgeCutoff: (value: Dayjs | null) => void;
  purgePreview: PurgePreview | null;
  previewLoading: boolean;
  purgeLoading: boolean;
  preview: () => Promise<void>;
  apply: () => Promise<void>;
}

export function useSystemCleanup(): UseSystemCleanupResult {
  const [purgeCutoff, setPurgeCutoff] = useState<Dayjs | null>(() => dayjs().startOf('day'));
  const [purgePreview, setPurgePreview] = useState<PurgePreview | null>(null);
  const [previewLoading, setPreviewLoading] = useState(false);
  const [purgeLoading, setPurgeLoading] = useState(false);

  const preview = useCallback(async () => {
    if (!purgeCutoff) {
      message.error('Select a cutoff date first');
      return;
    }
    setPreviewLoading(true);
    try {
      const result = await purgeRuns(purgeCutoff.toISOString(), true);
      setPurgePreview(result);
    } catch (err) {
      message.errorFrom(err as Error, 'Failed to preview cleanup');
    } finally {
      setPreviewLoading(false);
    }
  }, [purgeCutoff]);

  const apply = useCallback(async () => {
    if (!purgeCutoff) {
      message.error('Select a cutoff date first');
      return;
    }
    setPurgeLoading(true);
    try {
      const result = await purgeRuns(purgeCutoff.toISOString(), false);
      message.success(`Deleted ${result?.candidate_run_count || 0} runs`);
      setPurgePreview(result);
    } catch (err) {
      message.errorFrom(err as Error, 'Failed to delete old runs');
    } finally {
      setPurgeLoading(false);
    }
  }, [purgeCutoff]);

  return {
    purgeCutoff,
    setPurgeCutoff,
    purgePreview,
    previewLoading,
    purgeLoading,
    preview,
    apply,
  };
}
