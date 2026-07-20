import { render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { FlowMetaPanel } from './FlowMetaPanel.jsx';

function createEditor(overrides = {}) {
  return {
    flowMeta: {
      codingAgent: 'codex',
      title: 'Review change',
      flowId: 'review-change',
      description: 'Review a proposed change',
      teamCode: 'PLATFORM',
      scope: 'organization',
      platformCode: 'BACK',
      tags: ['review'],
      flowKind: 'code',
      riskLevel: 'medium',
      publicationStatus: 'draft',
      status: 'draft',
      startNodeId: 'analyze',
      failureNodeId: 'failed',
      failOnMissingDeclaredOutput: true,
      failOnMissingExpectedMutation: false,
      multirepository: false,
    },
    updateFlowMeta: vi.fn(),
    handleFlowIdChange: vi.fn(),
    handleScopeChange: vi.fn(),
    handleStartNodeChange: vi.fn(),
    handleFailureNodeChange: vi.fn(),
    isReadOnly: false,
    isCreateMode: true,
    versionOptions: [],
    nodes: [
      { id: 'analyze', data: { nodeKind: 'ai' } },
      { id: 'failed', data: { nodeKind: 'terminal' } },
    ],
    ...overrides,
  };
}

describe('FlowMetaPanel', () => {
  it('groups all flow fields into semantic IDE sections', () => {
    render(<FlowMetaPanel editor={createEditor()} />);

    for (const name of ['Identity', 'Ownership', 'Classification', 'Routing', 'Guards']) {
      expect(screen.getByRole('group', { name })).toBeInTheDocument();
    }
    expect(screen.getByLabelText('Flow ID')).toBeEnabled();
    expect(screen.getByRole('switch', { name: 'Stop Flow if expected output is missing' })).toBeChecked();
    expect(screen.getByRole('switch', { name: 'Stop Flow if expected mutation is missing' })).not.toBeChecked();
    expect(screen.getByRole('switch', { name: 'Multirepository flow' })).not.toBeChecked();
    expect(screen.getByText('Coding agent *')).toBeInTheDocument();
    expect(screen.getByText('Failure node *')).toBeInTheDocument();
  });

  it('locks the stable ID and shows publication state outside create mode', () => {
    render(<FlowMetaPanel editor={createEditor({ isCreateMode: false })} />);

    expect(screen.getByLabelText('Flow ID')).toBeDisabled();
    expect(screen.getByText('Publication')).toBeInTheDocument();
    expect(screen.getByText('draft')).toBeInTheDocument();
  });
});
