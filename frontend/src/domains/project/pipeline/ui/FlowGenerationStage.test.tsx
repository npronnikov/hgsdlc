import { render, screen } from '@testing-library/react';
import { beforeEach, describe, expect, it } from 'vitest';
import i18next from 'i18next';
import { FlowGenerationStage } from './FlowGenerationStage';

const props = {
  task: '', onTaskChange: () => {}, onPressEnter: () => {},
  projects: [{ id: 'p1', name: 'Project' }],
  profiles: [], profilesLoading: false, profilesError: false,
  selectedProject: 'p1', setSelectedProject: () => {},
  selectedProfileId: null, setSelectedProfileId: () => {},
  launching: false, hasRepository: false, onStartRun: () => {},
};

describe('product owner configuration selector', () => {
  beforeEach(async () => { await i18next.changeLanguage('en'); });

  it('explains when no configuration is open', () => {
    render(<FlowGenerationStage {...props} />);
    expect(screen.getByRole('status')).toHaveTextContent('No configurations are open');
    expect(screen.getByRole('button', { name: 'Run' })).toBeDisabled();
  });

  it('shows load errors separately from an empty list', () => {
    render(<FlowGenerationStage {...props} profilesError />);
    expect(screen.getByRole('alert')).toHaveTextContent('Failed to load launch configurations');
    expect(screen.queryByText(/No configurations are open/)).not.toBeInTheDocument();
  });
});
