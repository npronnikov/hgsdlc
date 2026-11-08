import { fireEvent, render, screen } from '@testing-library/react';
import i18next from 'i18next';
import { beforeEach, expect, it, vi } from 'vitest';
import { McpPreflightSection } from './McpPreflightSection';

beforeEach(async () => { await i18next.changeLanguage('ru'); });

it('shows the unavailable MCP ref and node with a retry action', () => {
  const retry = vi.fn();
  render(<McpPreflightSection preflight={{
    issues: [{ node_id: 'implement', mcp_ref: 'demo-ticket', code: 'MCP_REF_NOT_FOUND' }],
    loading: false, error: null, ready: false, retry,
  }} />);

  expect(screen.getByRole('alert')).toHaveTextContent('MCP-ссылки недоступны для этого проекта');
  expect(screen.getByRole('alert')).toHaveTextContent('demo-ticket (нода implement)');
  fireEvent.click(screen.getByRole('button', { name: /повторить/i }));
  expect(retry).toHaveBeenCalledTimes(1);
});
