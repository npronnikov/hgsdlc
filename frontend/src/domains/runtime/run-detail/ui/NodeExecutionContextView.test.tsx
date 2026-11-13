import { render, screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { NodeExecutionContextView } from './NodeExecutionContextView';

describe('NodeExecutionContextView', () => {
  it('shows the artifact scope when a declaration has no runtime artifact key', () => {
    render(
      <NodeExecutionContextView
        executionContextRows={[]}
        producedArtifacts={[{ scope: 'run', path: 'questions.form.json' }]}
        configuredSkillRefs={[]}
        configuredSubagentRefs={[]}
      />,
    );

    expect(screen.getByText('run')).toBeInTheDocument();
    expect(screen.getByText(/questions\.form\.json/)).toBeInTheDocument();
    expect(screen.queryByText('undefined')).not.toBeInTheDocument();
  });
});
