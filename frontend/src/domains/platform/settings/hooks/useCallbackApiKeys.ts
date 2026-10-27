/**
 * useCallbackApiKeys — живые (не отозванные) API-ключи для селекта ключа
 * колбека в форме адаптера. Сеть в hooks (§5.6): ui не импортирует api.
 */
import { useEffect, useState } from 'react';

import { listApiKeys } from '../api';
import type { ApiKey } from '../model/types';

export function useCallbackApiKeys(enabled: boolean): ApiKey[] {
  const [apiKeys, setApiKeys] = useState<ApiKey[]>([]);

  useEffect(() => {
    if (!enabled || apiKeys.length > 0) {
      return;
    }
    let cancelled = false;
    void listApiKeys()
      .then((keys) => {
        if (!cancelled) setApiKeys(keys.filter((key) => !key.revoked_at));
      })
      .catch(() => undefined);
    return () => {
      cancelled = true;
    };
  }, [enabled, apiKeys.length]);

  return apiKeys;
}
