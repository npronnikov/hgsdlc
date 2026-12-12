import { host } from '@shared/platform/host';
import { useState } from 'react';
import { defaultServer, normalizeServer, server, switchServer } from './connection';

export async function checkServer(target: string): Promise<void> {
  const response = await host.fetch((target || '.') + '/api/auth/config', {
    credentials: 'omit', redirect: 'error', cache: 'no-store',
    headers: { Accept: 'application/json', 'Content-Type': 'application/json' }, signal: AbortSignal.timeout(10000),
  });
  if (!response.ok) throw new Error('Connection failed');
  const payload = await response.json();
  const config = payload?.status === 'ok' ? payload.data : payload;
  if (typeof config?.enabled !== 'boolean') throw new Error('Invalid server response');
}

export function useConnection() {
  const [value, setValue] = useState(server);
  const [checking, setChecking] = useState(false);
  const [error, setError] = useState('');
  const connect = async () => {
    let target: string;
    try {
      target = normalizeServer(value) || defaultServer;
    } catch {
      setError('desktop.invalid');
      return;
    }
    setChecking(true);
    try {
      await checkServer(target);
      if (target !== server) switchServer(target);
      else setValue(server);
    } catch {
      setError('desktop.unreachable');
    } finally {
      setChecking(false);
    }
  };
  const edit = (input: string) => {
    setValue(input);
    setError('');
  };
  return { value, checking, error, connect, edit };
}
