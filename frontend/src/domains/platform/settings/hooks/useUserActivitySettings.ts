/**
 * useUserActivitySettings — state hook для UserActivitySettingsSection.
 * Инкапсулирует чтение и изменение включения/срока хранения типов журнала действий.
 * UI — только отображает.
 */

import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { message } from '@shared/index';
import type { ActivityCategorySettings } from '@domains/activity';
import {
  listUserActivitySettings,
  updateUserActivityCategory,
  type UpdateUserActivityCategoryPatch,
} from '../api';

export interface UseUserActivitySettingsResult {
  items: ActivityCategorySettings[];
  /** ключ типа, изменение которого сейчас сохраняется */
  savingKey: string | null;
  update: (item: ActivityCategorySettings, patch: UpdateUserActivityCategoryPatch) => Promise<void>;
}

export function useUserActivitySettings(): UseUserActivitySettingsResult {
  const { t } = useTranslation();
  const [items, setItems] = useState<ActivityCategorySettings[]>([]);
  const [savingKey, setSavingKey] = useState<string | null>(null);

  useEffect(() => {
    let active = true;
    void listUserActivitySettings()
      .then((data) => { if (active) setItems(data); })
      .catch((err: unknown) => { if (active) message.errorFrom(err, t('settingsPage.userActivityFailedLoad')); });
    return () => { active = false; };
  }, [t]);

  const update = useCallback(async (item: ActivityCategorySettings, patch: UpdateUserActivityCategoryPatch): Promise<void> => {
    setSavingKey(item.key);
    try {
      const updated = await updateUserActivityCategory(item.key, patch);
      setItems((prev) => prev.map((entry) => (entry.key === item.key ? updated : entry)));
      message.success(t('settingsPage.settingsSaved'));
    } catch (err) {
      message.errorFrom(err, t('settingsPage.userActivityFailedSave'));
    } finally {
      setSavingKey(null);
    }
  }, [t]);

  return { items, savingKey, update };
}
