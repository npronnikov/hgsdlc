/**
 * RunDraftModal — проект выбирается в модалке (селект с поиском, паритет со
 * страницей запуска); жёсткие блоки — алертом и гейтят OK вместе с мягкой
 * готовностью репо-выбора; репо-секция — только выбор репозиториев + сводка.
 */
import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen } from '@testing-library/react';
import { Form } from 'antd';

import { TESTIDS } from '@shared/index';
import { RunDraftModal } from './RunDraftModal';
import type { FlowDebugLaunchBlock, RunDraftRepoSelection } from '../hooks/useFlowDebugger';

const PROJECTS = [
  { id: 'p1', name: 'Alpha Multi' },
  { id: 'p2', name: 'Beta Single' },
];

function makeRepoSelection(overrides: Partial<RunDraftRepoSelection> = {}): RunDraftRepoSelection {
  return {
    projectRepositoryAliases: ['a', 'b'],
    selectedRepositoryAliases: ['a', 'b'],
    onSelectedRepositoryAliasesChange: vi.fn(),
    draftIsMultirepository: false,
    draftFlowAliases: [],
    effectiveMapping: {},
    missingFlowAliases: [],
    duplicateTargets: [],
    contextOnlyAliases: [],
    ...overrides,
  };
}

function ModalHost({
  repoSelection,
  selectedProjectId = 'p1',
  launchBlock = null,
  reposReady = true,
}: {
  repoSelection?: RunDraftRepoSelection | null;
  selectedProjectId?: string | null;
  launchBlock?: FlowDebugLaunchBlock | null;
  reposReady?: boolean;
}): JSX.Element {
  const [form] = Form.useForm<{ feature_request: string; env: Record<string, string> }>();
  return (
    <RunDraftModal
      open
      starting={false}
      runDraftForm={form}
      runDraftRequiredEnvVars={[]}
      projects={PROJECTS}
      selectedProjectId={selectedProjectId}
      onSelectedProjectIdChange={vi.fn()}
      launchBlock={launchBlock}
      reposReady={reposReady}
      repoSelection={repoSelection}
      onOk={vi.fn()}
      onCancel={vi.fn()}
    />
  );
}

describe('RunDraftModal — выбор проекта и репо-секция', () => {
  beforeEach(() => {
    vi.clearAllMocks();
  });

  it('проект выбирается в модалке: селект с опциями проектов и предвыбранным значением', () => {
    render(<ModalHost repoSelection={null} />);
    const projectSelect = screen.getByTestId(TESTIDS.flowDebug.projectSelect);
    expect(projectSelect).toBeInTheDocument();
    expect(projectSelect).toHaveTextContent('Alpha Multi');
  });

  it('OK задизейблен, пока проект не выбран (reposReady=false)', () => {
    render(<ModalHost repoSelection={null} selectedProjectId={null} reposReady={false} />);
    expect(screen.getByTestId(TESTIDS.flowDebug.runDraftConfirm)).toBeDisabled();
  });

  it('жёсткий блок: алерт с причиной и OK disabled', () => {
    render(<ModalHost
      repoSelection={null}
      launchBlock={{ key: 'flowDebug.hintMultirepoDraftNeedsMultirepoProject' }}
    />);
    expect(screen.getByTestId(TESTIDS.flowDebug.runDraftLaunchBlock)).toHaveTextContent(
      'A multirepository draft requires a project with multiple repositories',
    );
    expect(screen.getByTestId(TESTIDS.flowDebug.runDraftConfirm)).toBeDisabled();
  });

  it('single-repo драфт: только выбор репозиториев, без маппинга и сводки', () => {
    render(<ModalHost repoSelection={makeRepoSelection()} />);
    expect(screen.getByTestId(TESTIDS.flowDebug.runDraftRepoSelect)).toBeInTheDocument();
    expect(screen.queryByTestId(TESTIDS.flowDebug.runDraftMappingSummary)).toBeNull();
    expect(screen.queryByTestId(TESTIDS.flowDebug.runDraftMappingError)).toBeNull();
  });

  it('multirepo драфт: сводка «репозиторий → псевдоним» текстом, OK активен', () => {
    render(<ModalHost repoSelection={makeRepoSelection({
      draftIsMultirepository: true,
      draftFlowAliases: ['x', 'y'],
      effectiveMapping: { x: 'a', y: 'b' },
    })} />);
    const summary = screen.getByTestId(TESTIDS.flowDebug.runDraftMappingSummary);
    expect(summary).toHaveTextContent('a → x');
    expect(summary).toHaveTextContent('b → y');
    expect(screen.queryByTestId(TESTIDS.flowDebug.runDraftMappingError)).toBeNull();
    expect(screen.getByTestId(TESTIDS.flowDebug.runDraftConfirm)).toBeEnabled();
  });

  it('multirepo драфт: невыбранный в таргеты репо помечается «только контекст»', () => {
    render(<ModalHost repoSelection={makeRepoSelection({
      draftIsMultirepository: true,
      draftFlowAliases: ['x'],
      effectiveMapping: { x: 'a' },
      contextOnlyAliases: ['b'],
    })} />);
    expect(screen.getByTestId(TESTIDS.flowDebug.runDraftMappingSummary)).toHaveTextContent('b → context only');
  });

  it('не хватает репо на алиасы драфта: ошибка видна, OK disabled', () => {
    render(<ModalHost
      repoSelection={makeRepoSelection({
        draftIsMultirepository: true,
        draftFlowAliases: ['x', 'y'],
        effectiveMapping: { x: 'a' },
        missingFlowAliases: ['y'],
      })}
      reposReady={false}
    />);
    expect(screen.getByTestId(TESTIDS.flowDebug.runDraftMappingError)).toBeInTheDocument();
    expect(screen.getByTestId(TESTIDS.flowDebug.runDraftConfirm)).toBeDisabled();
  });
});
