import { render, screen } from '@testing-library/react';
import i18next from 'i18next';
import { afterEach, describe, expect, it } from 'vitest';
import { McpDiagnosticsPanel } from './McpDiagnosticsPanel';

describe('McpDiagnosticsPanel', () => {
  afterEach(async () => { await i18next.changeLanguage('en'); });

  it('shows only the connection status even for a response with extra inventory fields', () => {
    const response = { success: true, tool_count: 7 } as const;
    render(<McpDiagnosticsPanel result={response} />);
    expect(screen.getByTestId('mcp-diagnostic-result').textContent).toBe('The agent reports that the server is connected.');
  });

  it('localizes a known error and hides raw agent details even for administrators', async () => {
    await i18next.changeLanguage('ru');
    const failure = {
      success: false, stage: 'AGENT_STATUS', error_code: 'AUTH_REQUIRED',
      error: 'Agent reports an authentication error', output: 'Response from agent',
    } as const;
    render(<McpDiagnosticsPanel result={failure} administrator />);
    expect(screen.getByRole('alert')).toHaveTextContent(/требует аутентификации/);
    expect(screen.getByRole('alert')).not.toHaveTextContent(failure.error);
    expect(screen.queryByText(failure.error)).not.toBeInTheDocument();
    expect(screen.queryByText(failure.output)).not.toBeInTheDocument();
  });

  it.each([
    ['ru', 'AGENT_STATUS', 'AGENT_AUTH_REQUIRED', /авторизация для создания ACP-сессии/i],
    ['en', 'AGENT_STATUS', 'AGENT_AUTH_REQUIRED', /authentication to open an ACP session/i],
    ['ru', 'APPROVAL', 'APPROVAL_PENDING', /попросите администратора.+проверку/i],
    ['en', 'APPROVAL', 'APPROVAL_PENDING', /ask an administrator.+check/i],
    ['ru', 'UNSUPPORTED', 'UNSUPPORTED_CLAUDE_OPTIONS', /Claude ACP.+параметры connection/i],
    ['en', 'UNSUPPORTED', 'UNSUPPORTED_CLAUDE_OPTIONS', /Claude ACP.+custom connection options/i],
    ['ru', 'UNSUPPORTED', 'UNSUPPORTED_CWD', /вложенн.+каталог/i],
    ['en', 'UNSUPPORTED', 'UNSUPPORTED_CWD', /subdirector/i],
    ['ru', 'BUSY', undefined, /проверки MCP заняты/i],
    ['en', 'BUSY', undefined, /diagnostics are busy/i],
    ['ru', 'CONFIGURATION', 'NEW_SECRET_REQUIRED', /введите новый секрет/i],
    ['en', 'CONFIGURATION', 'NEW_SECRET_REQUIRED', /enter a new secret/i],
  ] as const)('shows a localized reason in %s for %s / %s', async (language, stage, code, message) => {
    await i18next.changeLanguage(language);
    render(<McpDiagnosticsPanel result={{ success: false, stage, error_code: code, error: 'raw error' }} />);
    expect(screen.getByRole('alert')).toHaveTextContent(message);
    expect(screen.queryByText('raw error')).not.toBeInTheDocument();
    expect(screen.getByRole('alert')).not.toHaveTextContent('settingsPage.');
  });

  it('falls back to a localized message for an unknown stage from a newer server', async () => {
    await i18next.changeLanguage('ru');
    // @ts-expect-error This response is intentionally outside the current API contract.
    render(<McpDiagnosticsPanel result={{ success: false, stage: 'UNLISTED', error_code: 'UNKNOWN', error: 'raw error' }} />);
    expect(screen.getByRole('alert')).toHaveTextContent('Диагностика MCP завершилась ошибкой');
    expect(screen.queryByText('raw error')).not.toBeInTheDocument();
    expect(screen.getByRole('alert')).not.toHaveTextContent('settingsPage.');
  });

  it('keeps actionable, uncoded configuration validation details available to project managers', () => {
    const failure = { success: false, stage: 'CONFIGURATION', error: 'connection.auth.type must be NONE or BEARER' } as const;
    render(<McpDiagnosticsPanel result={failure} />);
    expect(screen.getByText(failure.error)).toBeInTheDocument();
  });

  it('shows that the selected OpenCode agent is unsupported', async () => {
    await i18next.changeLanguage('ru');
    render(<McpDiagnosticsPanel result={{ success: false, agent: 'opencode', stage: 'UNSUPPORTED' }} />);
    expect(screen.getByRole('alert')).toHaveTextContent('Проверка не поддерживается');
  });
});
