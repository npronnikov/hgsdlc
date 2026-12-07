import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { McpDiagnosticsPanel } from './McpDiagnosticsPanel';

describe('McpDiagnosticsPanel', () => {
  it('shows only the count on success, including zero', () => {
    render(<McpDiagnosticsPanel result={{ success: true, tool_count: 0 }} error={null} />);
    expect(screen.getByTestId('mcp-diagnostic-result').textContent).toBe('Tools returned: 0');
  });

  it('shows a connection without inventing a tool count', () => {
    render(<McpDiagnosticsPanel result={{ success: true }} error={null} />);
    expect(screen.getByText('The agent reports that the server is connected.')).toBeInTheDocument();
  });

  it('explains the separate flow setup after a successful OpenCode check', () => {
    const { rerender } = render(<McpDiagnosticsPanel result={{ success: true, agent: 'opencode' }} error={null} />);
    const hint = 'To use this server in a flow, also add it to the OpenCode configuration used by the flow (opencode.json).';
    expect(screen.getByText(hint)).toBeVisible();

    rerender(<McpDiagnosticsPanel result={{ success: true, agent: 'qwen' }} error={null} />);
    expect(screen.queryByText(hint)).not.toBeInTheDocument();
  });

  it('shows stage, reason and agent output on a local failure', () => {
    const failure = { success: false, stage: 'TOOLS_LIST', error: 'MCP diagnostic timeout', output: 'Agent returned an error' } as const;
    render(<McpDiagnosticsPanel result={failure} error={null} />);
    expect(screen.getByText('Retrieving tools')).toBeInTheDocument();
    expect(screen.getByText(failure.error)).toBeInTheDocument();
    expect(screen.getByText(failure.output)).toBeInTheDocument();
    expect(screen.queryByText(/Tools returned/)).not.toBeInTheDocument();
  });
});
