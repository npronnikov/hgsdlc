import { describe, expect, it } from 'vitest';

import type { Role } from '@shared/index';
import { buildNavItems } from './AppShell';

describe('AppShell navigation', () => {
  it.each<Role>(['ADMIN', 'FLOW_CONFIGURATOR', 'PRODUCT_OWNER', 'TEAM_MEMBER'])(
    'does not expose the experimental benchmark section to %s',
    (role) => {
      const keys = buildNavItems([role], (key) => key).map((item) => item.key);

      expect(keys).not.toContain('/benchmark');
      expect(keys).not.toContain('nav-bench-section-divider');
    },
  );
});
