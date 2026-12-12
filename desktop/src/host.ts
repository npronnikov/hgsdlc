import { Channel, invoke } from '@tauri-apps/api/core';
import { fetch as nativeFetch } from '@tauri-apps/plugin-http';
import type { ClientHost } from '../../frontend/src/shared/platform/contract';

export const host: ClientHost = {
  defaultServer: 'http://127.0.0.1:8080',

  async fetch(url, options = {}) {
    try {
      return await nativeFetch(url, { ...options, maxRedirections: 0, connectTimeout: 10000 });
    } catch (error) {
      if (options.signal?.aborted) throw new DOMException('Aborted', 'AbortError');
      throw error instanceof Error ? error : new Error(String(error));
    }
  },

  notifications: {
    permission: request => invoke('permission', { request }),
    setBadge: count => invoke('set_gate_badge', { count }),
    async show(title, body, onClick) {
      let active = true;
      const clicked = new Channel<void>(() => {
        if (!active) return;
        void invoke('show_main');
        onClick();
      });
      const id = await invoke<string>('notify_gate', { title, body, clicked });
      return {
        close() {
          if (!active) return;
          active = false;
          if (id) void invoke('dismiss_gate', { id }).catch(() => {});
        },
      };
    },
  },
};
