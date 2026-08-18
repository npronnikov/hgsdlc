import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { RunModelResolutionNotice } from './RunModelResolutionNotice';

describe('RunModelResolutionNotice', () => {
  it('shows replacements, implicit consent and defaulted nodes', () => {
    render(
      <RunModelResolutionNotice
        launchSource="run_console"
        resolution={{
          version: 1,
          selected_model: 'model-a',
          available_models: ['model-a'],
          defaulted_node_ids: ['draft'],
          replacements: [{
            node_id: 'review',
            configured_model: 'old-model',
            effective_model: 'model-a',
          }],
          confirmation: 'implicit',
        }}
      />,
    );

    expect(screen.getByText(/models were replaced/i)).toBeInTheDocument();
    expect(screen.getByText(/review: old-model → model-a/i)).toBeInTheDocument();
    expect(screen.getByText('implicit')).toBeInTheDocument();
    expect(screen.getByText('draft')).toBeInTheDocument();
  });

  it('renders nothing for a legacy run', () => {
    const { container } = render(<RunModelResolutionNotice resolution={null} />);
    expect(container).toBeEmptyDOMElement();
  });
});
