import { afterEach, describe, expect, it, vi } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import i18next from 'i18next';

vi.mock('../hooks', () => ({ useProductPipeline: vi.fn() }));
vi.mock('./IdeaStage', () => ({ IdeaStage: () => null }));
vi.mock('./FlowGenerationStage', () => ({ FlowGenerationStage: () => null }));
vi.mock('./RequirementsStage', () => ({ RequirementsStage: () => null }));
vi.mock('./RunStage', () => ({ RunStage: () => null }));

import { useProductPipeline } from '../hooks';
import { ProductPipelinePage } from './ProductPipelinePage';

describe('product owner launch confirmation', () => {
  afterEach(async () => {
    await i18next.changeLanguage('en');
  });

  it('shows saved configuration and repository settings as read-only values', async () => {
    await i18next.changeLanguage('en');
    vi.mocked(useProductPipeline).mockReturnValue({
      isRunLayoutActive: false,
      shouldRenderHeadline: false,
      isStageVisible: false,
      isRunningFlow: false,
      launchConfirmOpen: true,
      launching: false,
      selectedProject: 'project-1',
      selectedProjectRecord: { id: 'project-1', name: 'Project Alpha' },
      selectedProfile: {
        id: 'profile-1', name: 'Ready configuration', flow_canonical_name: 'flow@1.0',
        publish_mode: 'pr', gate_mode: 'skip_all_gates',
      },
      flows: [{ flow_id: 'flow-1', canonical_name: 'flow@1.0', title: 'Flow Alpha' }],
      launchRepository: { alias: 'repository-1', repo_url: 'https://example.test/repo', default_branch: 'develop' },
    } as ReturnType<typeof useProductPipeline>);

    render(<ProductPipelinePage />);
    const dialog = await screen.findByRole('dialog');
    expect(dialog).toHaveAccessibleName('Launch parameters');
    expect(within(dialog).getByRole('button', { name: 'Run' })).toBeInTheDocument();
    expect(within(dialog).getByText('Project Alpha')).toBeInTheDocument();
    expect(within(dialog).getByText('Ready configuration')).toBeInTheDocument();
    expect(within(dialog).getByText('Flow Alpha')).toBeInTheDocument();
    expect(within(dialog).getByText('repository-1')).toBeInTheDocument();
    expect(within(dialog).getByText('develop')).toBeInTheDocument();
    expect(within(dialog).getByText('Pull request')).toBeInTheDocument();
    expect(within(dialog).getByText('Skip all gates')).toBeInTheDocument();
    expect(within(dialog).queryByRole('textbox')).not.toBeInTheDocument();
    expect(within(dialog).queryByRole('combobox')).not.toBeInTheDocument();

    await i18next.changeLanguage('ru');
    await waitFor(() => expect(dialog).toHaveAccessibleName('Параметры запуска'));
    expect(within(dialog).getByRole('button', { name: 'Запустить' })).toBeInTheDocument();
  });
});
