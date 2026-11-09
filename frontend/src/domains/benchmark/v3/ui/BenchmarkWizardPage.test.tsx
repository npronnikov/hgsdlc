import { act, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import type { ReactNode } from 'react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import i18n from '@shared/i18n/index';
import { BenchmarkWizardPage } from './BenchmarkWizardPage';

vi.mock('@app/shell', () => ({ HeaderActionsPortal: ({ children }: { children: ReactNode }) => <>{children}</> }));
vi.mock('@domains/project/projects/api/projectsApi', () => ({ listProjects: vi.fn().mockResolvedValue([]) }));
vi.mock('@domains/runtime/run-launch/api/runLaunchApi', () => ({ fetchFlows: vi.fn().mockResolvedValue([]) }));
vi.mock('../api/benchmarkApi', () => ({}));

describe('BenchmarkWizardPage localization', () => {
  beforeEach(() => { localStorage.removeItem('hgsdlc.benchmark.v3.wizard'); });

  it('updates form labels when the language changes', async () => {
    await i18n.changeLanguage('ru');
    render(<MemoryRouter><BenchmarkWizardPage /></MemoryRouter>);

    expect(await screen.findByText('Сценарий 1 · эталон')).toBeInTheDocument();
    expect(screen.getByText('Сценарий 2 · кандидат')).toBeInTheDocument();
    expect(screen.getByText('Репозитории')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Продолжить' })).toBeInTheDocument();

    await act(async () => { await i18n.changeLanguage('en'); });
    expect(screen.getByText('Flow 1 · Reference')).toBeInTheDocument();
    expect(screen.getByText('Flow 2 · Challenger')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Continue' })).toBeInTheDocument();
  });
});
