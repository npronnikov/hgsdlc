import { describe, expect, it, vi, beforeEach } from 'vitest';
import { renderHook, waitFor } from '@testing-library/react';

import { useFlowCatalog } from './useFlowCatalog';

/**
 * Пикер ноды и черновики каталога.
 *
 * Раньше опции с status != published были disabled — автор скилла не мог обкатать его на
 * прогоне до публикации. Теперь черновик выбираем и помечен; запрос идёт с include_drafts,
 * иначе listLatest отдаёт по одному элементу на id и черновик поверх опубликованной версии
 * в список вообще не попадает.
 */
const requested: string[] = [];
let failSkills = false;
let hangSkills = false;

vi.mock('@shared/api/request', () => ({
  apiRequest: vi.fn(async (path: string) => {
    requested.push(path);
    if (path.startsWith('/skills')) {
      if (hangSkills) {
        return new Promise(() => {});
      }
      if (failSkills) {
        throw new Error('skills unavailable');
      }
      return [
        {
          skill_id: 'my-skill', name: 'My Skill', canonical_name: 'my-skill@1.0',
          version: '1.0', status: 'published', coding_agent: 'claude', scope: 'organization',
        },
        {
          skill_id: 'my-skill', name: 'My Skill', canonical_name: 'my-skill@1.1',
          version: '1.1', status: 'draft', coding_agent: 'claude', scope: 'organization',
        },
      ];
    }
    if (path === '/settings/mcp-servers') {
      return [{
        id: 'mcp-1',
        canonical_name: 'github',
        description: 'GitHub',
        enabled: true,
        transport: 'STDIO',
      }];
    }
    return [];
  }),
}));

describe('useFlowCatalog draft handling', () => {
  beforeEach(() => {
    requested.length = 0;
    failSkills = false;
    hangSkills = false;
  });

  it('requests catalog lists with include_drafts', async () => {
    renderHook(() => useFlowCatalog({ codingAgent: 'claude' }));

    await waitFor(() => expect(requested.length).toBeGreaterThan(0));
    expect(requested).toContain('/skills?include_drafts=true');
    expect(requested).toContain('/subagents?include_drafts=true');
  });

  it('offers a draft alongside the published version and never disables it', async () => {
    const { result } = renderHook(() => useFlowCatalog({ codingAgent: 'claude' }));

    await waitFor(() => expect(result.current.skillOptions).toHaveLength(2));
    const values = result.current.skillOptions.map((option) => option.value);
    expect(values).toEqual(['my-skill@1.0', 'my-skill@1.1']);
    // Ни одна опция не заблокирована: запрет на draft-ссылку живёт на публикации флоу.
    expect(result.current.skillOptions.every((option) => !option.disabled)).toBe(true);
    // Черновик помечен, чтобы его не приняли за опубликованную версию.
    const draft = result.current.skillOptions.find((option) => option.value === 'my-skill@1.1');
    expect(String(draft?.label)).toMatch(/1\.1/);
    expect(String(draft?.label)).not.toEqual(String(result.current.skillOptions[0]?.label));
  });

  it('finishes loading the MCP catalog when an unrelated catalog request fails', async () => {
    failSkills = true;

    const { result } = renderHook(() => useFlowCatalog({ codingAgent: 'claude' }));

    await waitFor(() => expect(result.current.mcpServersLoaded).toBe(true));
    expect(result.current.mcpServersCatalog.map((server) => server.canonical)).toEqual(['github']);
  });

  it('finishes loading the MCP catalog without waiting for an unrelated request', async () => {
    hangSkills = true;

    const { result } = renderHook(() => useFlowCatalog({ codingAgent: 'claude' }));

    await waitFor(() => expect(result.current.mcpServersLoaded).toBe(true));
    expect(result.current.mcpServersCatalog.map((server) => server.canonical)).toEqual(['github']);
  });
});
