import { useEffect, useState, useSyncExternalStore } from 'react';
import { apiAddress } from './connection';
import { host } from '@shared/platform/host';

const changed = 'hg:notification-settings';
type Permission = NotificationPermission | 'muted';

function subscribe(refresh: () => void) {
  const events = [changed, 'storage', 'focus', 'pageshow'];
  events.forEach(name => window.addEventListener(name, refresh));
  return () => events.forEach(name => window.removeEventListener(name, refresh));
}

export function useNotificationSettings(userId: string) {
  const scope = JSON.stringify([apiAddress, userId]);
  const key = 'hg.muted:' + scope;
  const [systemStatus, setStatus] = useState<Permission>('default');

  useEffect(() => {
    const notifications = host.notifications;
    if (!notifications) return;
    let active = true;
    let revision = 0;
    const refresh = () => {
      const current = ++revision;
      void notifications.permission(false).then(status => {
        if (active && current === revision) setStatus(status);
      }).catch(() => {
        if (active && current === revision) setStatus('denied');
      });
    };
    refresh();
    window.addEventListener('focus', refresh);
    window.addEventListener(changed, refresh);
    return () => {
      active = false;
      window.removeEventListener('focus', refresh);
      window.removeEventListener(changed, refresh);
    };
  }, []);

  const permission = useSyncExternalStore(subscribe, (): Permission => {
    if (!host.notifications || systemStatus === 'denied') return 'denied';
    const preference = localStorage.getItem(key);
    if (preference === '1') return 'muted';
    return preference === '0' ? 'granted' : 'default';
  });

  const toggle = async () => {
    if (permission === 'granted') {
      localStorage.setItem(key, '1');
    } else if (host.notifications) {
      const status = await host.notifications.permission(true);
      setStatus(status);
      if (status === 'granted') localStorage.setItem(key, '0');
    }
    window.dispatchEvent(new Event(changed));
  };

  return { scope, permission, toggle };
}
