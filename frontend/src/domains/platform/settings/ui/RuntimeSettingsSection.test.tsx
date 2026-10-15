import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Form } from 'antd';
import { expect, it, vi } from 'vitest';
import { apiRequest } from '@shared/api/request';
import { RuntimeSettingsSection } from './RuntimeSettingsSection';

vi.mock('@shared/api/request', async () => ({
  ...await vi.importActual<typeof import('@shared/api/request')>('@shared/api/request'),
  apiRequest: vi.fn(),
}));
vi.mock('@monaco-editor/react', () => ({ default: () => <textarea /> }));

it('gets agent choices from the backend instead of a built-in list', async () => {
  vi.mocked(apiRequest).mockResolvedValue({
    agents: [{ id: 'agent-from-server', label: 'Server supplied agent' }],
    default_coding_agent: 'agent-from-server',
    reserved_repository_aliases: [],
  });
  render(<Form><RuntimeSettingsSection
    readOnly={false}
    codingAgentValue=""
    onCodingAgentChange={vi.fn()}
    acpStatus={null}
    agentSettingsDefaults=""
    monacoTheme="vs"
    onLoadAgentCommandDefaults={vi.fn()}
    onLoadAgentSettingsDefaults={vi.fn()}
  /></Form>);

  await userEvent.click(screen.getAllByRole('combobox')[0]!);

  expect(await screen.findByText('Server supplied agent', {}, { timeout: 1500 })).toBeInTheDocument();
});
