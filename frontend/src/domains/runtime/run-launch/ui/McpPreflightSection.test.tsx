import { render, screen } from '@testing-library/react';
import i18next from 'i18next';
import { beforeEach, expect, it } from 'vitest';
import { McpPreflightSection } from './McpPreflightSection';

beforeEach(async () => { await i18next.changeLanguage('ru'); });

it('shows MCP refs by node in one small comma-separated line', () => {
  render(<McpPreflightSection preflight={{
    issues: [
      { node_id: 'ai-write-ticket', mcp_ref: 'demo-ticket', code: 'MCP_REF_NOT_FOUND' },
      { node_id: 'review', mcp_ref: 'docs', code: 'MCP_REF_DISABLED' },
    ],
    loading: false, error: null, ready: false,
  }} />);

  expect(screen.getByRole('alert')).toHaveTextContent('MCP-ссылки недоступны для этого проекта');
  const details = screen.getByText('ai-write-ticket → demo-ticket, review → docs');
  expect(details).toHaveClass('run-launch-mcp-preflight-details');
  expect(screen.getByRole('alert').querySelector('ul')).toBeNull();
  expect(screen.queryByRole('button', { name: /повторить/i })).not.toBeInTheDocument();
});
