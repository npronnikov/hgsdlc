/**
 * useSystemCleanup — state hook для SystemCleanupSection.
 */

import { useCallback, useState } from 'react';
import { useTranslation } from 'react-i18next';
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
  const { t } = useTranslation();
  const [purgeCutoff, setPurgeCutoff] = useState<Dayjs | null>(() => dayjs().startOf('day'));
  const [purgePreview, setPurgePreview] = useState<PurgePreview | null>(null);
  const [previewLoading, setPreviewLoading] = useState(false);
  const [purgeLoading, setPurgeLoading] = useState(false);

  const preview = useCallback(async () => {
    if (!purgeCutoff) {
      message.error(t('settingsPage.selectCutoffFirst'));
      return;
    }
    setPreviewLoading(true);
    try {
      const result = await purgeRuns(purgeCutoff.toISOString(), true);
      setPurgePreview(result);
    } catch (err) {
      message.errorFrom(err as Error, t('settingsPage.failedPreviewCleanup'));
    } finally {
      setPreviewLoading(false);
    }
  }, [purgeCutoff, t]);

  const apply = useCallback(async () => {
    if (!purgeCutoff) {
      message.error(t('settingsPage.selectCutoffFirst'));
      return;
    }
    setPurgeLoading(true);
    try {
      const result = await purgeRuns(purgeCutoff.toISOString(), false);
      message.success(t('settingsPage.deletedRunsCount', { count: result?.candidate_run_count || 0 }));
      setPurgePreview(result);
    } catch (err) {
      message.errorFrom(err as Error, t('settingsPage.failedDeleteOldRuns'));
    } finally {
      setPurgeLoading(false);
    }
  }, [purgeCutoff, t]);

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
