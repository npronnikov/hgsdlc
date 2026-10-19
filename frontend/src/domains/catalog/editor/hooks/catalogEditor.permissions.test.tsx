import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import { ConfigProvider } from 'antd';
import { beforeEach, expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/index';
import { PermissionVisibilityContext } from '@shared/rbac/PermissionVisibility';
import { PermissionModalProvider } from '@shared/rbac/PermissionModal';
import { useSkillEditor } from './useSkillEditor';
import { useSubagentEditor } from './useSubagentEditor';

const auth = vi.hoisted(() => ({ user: { username: 'editor', roles: [], permissions: { catalog_edit: true } } }));
vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  apiRequest: vi.fn(), useAuth: () => auth,
}));

function SkillHarness() {
  const editor = useSkillEditor({ skillIdParam: 'demo', isCreateRoute: false });
  return <><button disabled={!editor.selectedSkillId}
    onClick={() => void editor.withdrawPublication()}>Withdraw</button></>;
}
function SubagentHarness() {
  const editor = useSubagentEditor({ subagentIdParam: 'demo', isCreateRoute: false });
  return <><button disabled={!editor.selectedSubagentId}
    onClick={() => void editor.withdrawPublication()}>Withdraw</button></>;
}

beforeEach(() => {
  auth.user = { username: 'editor', roles: [], permissions: { catalog_edit: true } };
  vi.mocked(apiRequest).mockReset();
});

it.each(['skill', 'subagent'])('hides %s withdrawal confirmation with its protected editor and rejects its retained action', async kind => {
  const writes = vi.fn();
  vi.mocked(apiRequest).mockImplementation(async (path, options) => {
    if (options?.method === 'POST') { writes(path); return {}; }
    if (path === '/skills/demo' || path === '/subagents/demo') return { skill_id: 'demo', subagent_id: 'demo',
      name: 'Demo', version: '1.0', status: 'draft', publication_status: 'pending_approval', coding_agent: 'qwen',
      skill_markdown: 'skill draft', definition_content: 'subagent draft', scope: 'team', resource_version: 1 };
    return [];
  });
  const view = (visible: boolean) => <MemoryRouter><PermissionVisibilityContext.Provider value={visible}>
    <div id="catalog-editor" style={{ display: visible ? undefined : 'none' }}>
      <ConfigProvider getPopupContainer={() => document.getElementById('catalog-editor')!}>
        <PermissionModalProvider>{kind === 'skill' ? <SkillHarness /> : <SubagentHarness />}</PermissionModalProvider>
      </ConfigProvider>
    </div>
  </PermissionVisibilityContext.Provider></MemoryRouter>;
  const { rerender } = render(view(true));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Withdraw' })).toBeEnabled());
  fireEvent.click(screen.getByRole('button', { name: 'Withdraw' }));
  const dialog = await screen.findByRole('dialog');
  await waitFor(() => expect(dialog).toBeVisible());
  const confirm = within(dialog).getByRole('button', { name: 'Withdraw request' });
  auth.user.permissions.catalog_edit = false;
  rerender(view(false));
  expect(dialog).not.toBeVisible();
  fireEvent.click(confirm);
  expect(writes).not.toHaveBeenCalled();
});
