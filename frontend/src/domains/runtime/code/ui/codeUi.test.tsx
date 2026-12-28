// Слитный сьют: 13 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { beforeEach, vi, describe, it, expect, afterEach } from 'vitest';
import { createContext, useContext, useEffect, useLayoutEffect, useRef, useState } from 'react';
import type { ComponentType, ReactNode } from 'react';
import DiffViewer from './DiffViewer';
import type { DiffViewerProps } from './DiffViewer';
import { dbmlToMermaid } from '../model/dbmlToMermaid';
import { render, screen, fireEvent, within, waitFor, act } from '@testing-library/react';
import ChangedFilesList from './ChangedFilesList';
import ChangedFilesTree from './ChangedFilesTree';
import { CHANGED_FILES_VIEW_STORAGE_KEY } from '@domains/runtime/lib';
import type { CodeChange, CodeRepositoryGroup, CodeTreeData, DataSourceAdapter, CodeSelectionContext, DiffResult, FileData } from '../model/types';
import CodeFileTree from './CodeFileTree';
import { CodeChangesWorkbench } from './CodeChangesWorkbench';
import { createGateCodeDataSource } from '../api/gateCodeDataSource';
import { apiRequest } from '@shared/api/request';
import { selectionContext } from '../../gate/testing/commentFixtures';
import { PermissionModalProvider } from '@shared/rbac/PermissionModal';
import { MemoryRouter } from 'react-router-dom';
import { RequirePermission } from '@shared/rbac/guards';
import FileEditorPane from './FileEditorPane';
import FilePreview, { previewKindForPath } from './FilePreview';
import FormArtifactEditor from './FormArtifactEditor';

// Канонический мок-харнесс code-ui (рецепт merge-suites v2):
// @monaco-editor/react — сменные Editor/DiffEditor-дубли через monacoMock (null = дефолтные
// стабы фабрики: textarea-редактор + div-дифф); @shared/index — importActual-spread с тремя
// статическими theme-фн и сменными MarkdownPreview/MermaidBlock/isHumanForm/HumanFormViewer;
// ./DiffViewer, ./FilePreview, ./FormArtifactEditor — сменные компонент-дубли (null = настоящий);
// @shared/api/request — spread + apiRequest: vi.fn; @shared/auth/AuthContext — мутабельный auth
// (имя сохранено из saveOnSwitch-сьюта); ../model/dbmlToMermaid — spread + делегирование реалу.
// Файловый beforeEach сбрасывает все держатели; describe назначает свои дубли в своём beforeEach.


const monacoMock = vi.hoisted(() => ({
  Editor: null as null | ComponentType<Record<string, unknown>>,
  DiffEditor: null as null | ComponentType<Record<string, unknown>>,
}));
// Локальный monaco-бандл в jsdom не грузим: гейт обёрток открывается сразу
vi.mock('@shared/lib/monacoBootstrap', () => ({
  ensureMonaco: () => Promise.resolve({}),
  isMonacoReady: () => true,
}));
vi.mock('@monaco-editor/react', () => {
  // Дефолтные стабы покрывают большинство сьютов (textarea-редактор с data-readonly +
  // div-дифф); специализированные дубли (gateCaps/FileEditorPane/FormArtifactEditor/DiffViewer*)
  // назначаются describe-ами через monacoMock.Editor/DiffEditor в своих beforeEach.
  const DefaultEditor = ({ value, onChange, options }: {
    value?: string;
    onChange?: (value: string) => void;
    options?: { readOnly?: boolean };
  }) => (
    <textarea
      data-testid="editor"
      data-readonly={String(!!options?.readOnly)}
      value={value ?? ''}
      onChange={(event) => onChange && onChange(event.target.value)}
    />
  );
  const DefaultDiffEditor = () => <div data-testid="diff-editor" />;
  return {
    __esModule: true,
    default: (props: Record<string, unknown>) => {
      const Stub = monacoMock.Editor ?? DefaultEditor;
      return <Stub {...props} />;
    },
    DiffEditor: (props: Record<string, unknown>) => {
      const Stub = monacoMock.DiffEditor ?? DefaultDiffEditor;
      return <Stub {...props} />;
    },
  };
});

const sharedIndex = vi.hoisted(() => ({
  MarkdownPreview: null as null | ComponentType<{ markdown: string }>,
  MermaidBlock: null as null | ComponentType<{ chart: string }>,
  isHumanForm: null as null | ((payload: unknown) => unknown),
  HumanFormViewer: null as null | ComponentType<Record<string, unknown>>,
}));
vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return {
    ...actual,
    useThemeMode: () => ({ isDark: false }),
    configureMonacoThemes: () => {},
    getMonacoThemeName: () => 'vs',
    MarkdownPreview: (props: { markdown: string }) => {
      const Stub = sharedIndex.MarkdownPreview ?? actual.MarkdownPreview;
      return <Stub {...props} />;
    },
    MermaidBlock: (props: { chart: string }) => {
      const Stub = sharedIndex.MermaidBlock ?? actual.MermaidBlock;
      return <Stub {...props} />;
    },
    isHumanForm: (payload: unknown) => (sharedIndex.isHumanForm ? sharedIndex.isHumanForm(payload) : actual.isHumanForm(payload)),
    HumanFormViewer: (props: Record<string, unknown>) => {
      const Stub = (sharedIndex.HumanFormViewer ?? actual.HumanFormViewer) as unknown as ComponentType<Record<string, unknown>>;
      return <Stub {...props} />;
    },
  };
});

const auth = vi.hoisted(() => ({
  token: 'session',
  user: { username: 'alice', roles: [] as string[], permissions: { run_list: true } as Record<string, boolean> },
  refreshUser: vi.fn(),
}));
vi.mock('@shared/auth/AuthContext', async () => ({ ...await vi.importActual('@shared/auth/AuthContext'), useAuth: () => auth }));

vi.mock('@shared/api/request', async () => ({ ...await vi.importActual('@shared/api/request'), apiRequest: vi.fn() }));

const diffViewerMock = vi.hoisted(() => ({ Component: null as null | ComponentType<DiffViewerProps> }));
vi.mock('./DiffViewer', async () => {
  const actual = await vi.importActual<typeof import('./DiffViewer')>('./DiffViewer');
  return {
    ...actual,
    default: (props: DiffViewerProps) => {
      const Stub = diffViewerMock.Component ?? actual.default;
      return <Stub {...props} />;
    },
  };
});

const filePreviewMock = vi.hoisted(() => ({ Component: null as null | ComponentType<Record<string, unknown>> }));
vi.mock('./FilePreview', async () => {
  const actual = await vi.importActual<typeof import('./FilePreview')>('./FilePreview');
  return {
    ...actual,
    default: (props: Record<string, unknown>) => {
      const Stub = (filePreviewMock.Component ?? actual.default) as unknown as ComponentType<Record<string, unknown>>;
      return <Stub {...props} />;
    },
  };
});

const formArtifactEditorMock = vi.hoisted(() => ({ Component: null as null | ComponentType<Record<string, unknown>> }));
vi.mock('./FormArtifactEditor', async () => {
  const actual = await vi.importActual<typeof import('./FormArtifactEditor')>('./FormArtifactEditor');
  return {
    ...actual,
    default: (props: Record<string, unknown>) => {
      const Stub = formArtifactEditorMock.Component ?? actual.default;
      return <Stub {...props} />;
    },
  };
});

const dbmlActual = vi.hoisted(() => ({ dbmlToMermaid: null as null | typeof import('../model/dbmlToMermaid')['dbmlToMermaid'] }));
vi.mock('../model/dbmlToMermaid', async () => {
  const actual = await vi.importActual<typeof import('../model/dbmlToMermaid')>('../model/dbmlToMermaid');
  dbmlActual.dbmlToMermaid = actual.dbmlToMermaid;
  return { ...actual, dbmlToMermaid: vi.fn() };
});

beforeEach(() => {
  monacoMock.Editor = null;
  monacoMock.DiffEditor = null;
  sharedIndex.MarkdownPreview = null;
  sharedIndex.MermaidBlock = null;
  sharedIndex.isHumanForm = null;
  sharedIndex.HumanFormViewer = null;
  diffViewerMock.Component = null;
  filePreviewMock.Component = null;
  formArtifactEditorMock.Component = null;
  auth.token = 'session';
  auth.user = { username: 'alice', roles: [], permissions: { run_list: true } };
  vi.mocked(dbmlToMermaid).mockImplementation((...args) => dbmlActual.dbmlToMermaid!(...args));
});

const harness = vi.hoisted(() => {
  const make = (text: string) => ({
    text, host: null as HTMLDivElement | null, zones: new Map<string, { afterLineNumber: number; heightInPx?: number; domNode: HTMLElement }>(),
    modelHandlers: new Set<() => void>(), contentHandlers: new Set<() => void>(), layouts: [] as number[],
    getModel() { return { isDisposed: () => false, validateRange: (range: unknown) => range, getValueInRange: () => this.text }; },
    deltaDecorations: vi.fn((_old: unknown[], _next: unknown[]) => []),
    onDidChangeModel(handler: () => void) { this.modelHandlers.add(handler); return { dispose: () => this.modelHandlers.delete(handler) }; },
    onDidChangeModelContent(handler: () => void) { this.contentHandlers.add(handler); return { dispose: () => this.contentHandlers.delete(handler) }; },
    changeViewZones(callback: (accessor: unknown) => void) {
      callback({ addZone: (zone: { afterLineNumber: number; domNode: HTMLElement }) => { const id = String(Math.random()); this.zones.set(id, zone); this.host?.appendChild(zone.domNode); return id; },
        removeZone: (id: string) => { this.zones.get(id)?.domNode.remove(); this.zones.delete(id); },
        layoutZone: (id: string) => { this.layouts.push(this.zones.get(id)?.heightInPx ?? 0); } });
    },
  });
  return { base: make('old'), head: make('new'), lineChanges: [{ originalStartLineNumber: 1, originalEndLineNumber: 1, modifiedStartLineNumber: 1, modifiedEndLineNumber: 1 }], observers: [] as Array<{ callback: ResizeObserverCallback; disconnect: ReturnType<typeof vi.fn> }> };
});
const editors = vi.hoisted(() => {
  const make = (text: string) => ({
    text, context: undefined as undefined | ((event: { event: { posx: number; posy: number; preventDefault: () => void } }) => void),
    getSelection: () => ({ startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4, isEmpty: () => false }),
    getModel() { return { getValueInRange: () => this.text, isDisposed: () => false }; },
    onContextMenu(handler: never) { this.context = handler; return { dispose: () => { this.context = undefined; } }; },
    deltaDecorations: vi.fn((_old: string[], _next: unknown[]) => []), setSelection: vi.fn(), revealRangeInCenter: vi.fn(), focus: vi.fn(),
  });
  return { base: make('old'), head: make('new') };
});

describe('ChangedFilesList.test', () => {
const changes: CodeChange[] = [
  { path: 'a.js', status: 'modified' },
  { path: 'b.js', status: 'modified' },
];

describe('ChangedFilesList', () => {
  it('зовёт onSelect с путём файла по клику', () => {
    const onSelect = vi.fn();
    render(<ChangedFilesList changes={changes} selectedPath={null} onSelect={onSelect} />);
    fireEvent.click(screen.getByText('a.js'));
    expect(onSelect).toHaveBeenCalledWith('a.js');
  });

  it('для repository groups показывает repo_path, но выбирает workspace path', () => {
    const onSelect = vi.fn();
    render(
      <ChangedFilesList
        changes={[
          {
            path: 'front/app/page.tsx',
            repo_path: 'app/page.tsx',
            status: 'modified',
            repo_alias: 'front',
          },
        ]}
        repositoryGroups={
          [
            {
              alias: 'front',
              changes: [
                {
                  path: 'front/app/page.tsx',
                  repo_path: 'app/page.tsx',
                  status: 'modified',
                  repo_alias: 'front',
                },
              ],
            },
          ] as CodeRepositoryGroup[]
        }
        selectedPath={null}
        onSelect={onSelect}
      />,
    );
    fireEvent.click(screen.getByText('app/page.tsx'));
    expect(onSelect).toHaveBeenCalledWith('front/app/page.tsx');
  });

  it('показывает бейдж несохранённых правок только для файлов из dirtyPaths', () => {
    render(
      <ChangedFilesList
        changes={changes}
        selectedPath={null}
        onSelect={() => {}}
        dirtyPaths={new Set(['a.js'])}
      />,
    );
    const rowA = screen.getByText('a.js').closest('button');
    const rowB = screen.getByText('b.js').closest('button');
    expect(rowA).not.toBeNull();
    expect(rowB).not.toBeNull();
    expect(within(rowA as HTMLElement).queryByTestId('dirty-badge')).toBeInTheDocument();
    expect(within(rowB as HTMLElement).queryByTestId('dirty-badge')).toBeNull();
  });

  it('без dirtyPaths бейджей нет (обратная совместимость)', () => {
    render(<ChangedFilesList changes={changes} selectedPath={null} onSelect={() => {}} />);
    expect(screen.queryByTestId('dirty-badge')).toBeNull();
  });

  it('подсвечивает файлы из actionPaths (маркер «ожидает действия») только у нужных', () => {
    render(
      <ChangedFilesList
        changes={changes}
        selectedPath={null}
        onSelect={() => {}}
        actionPaths={new Set(['a.js'])}
      />,
    );
    const rowA = screen.getByText('a.js').closest('button');
    const rowB = screen.getByText('b.js').closest('button');
    expect(rowA).not.toBeNull();
    expect(rowB).not.toBeNull();
    expect(within(rowA as HTMLElement).queryByTestId('action-badge')).toBeInTheDocument();
    expect(within(rowB as HTMLElement).queryByTestId('action-badge')).toBeNull();
  });

  it('без actionPaths маркеров действия нет (обратная совместимость)', () => {
    render(<ChangedFilesList changes={changes} selectedPath={null} onSelect={() => {}} />);
    expect(screen.queryByTestId('action-badge')).toBeNull();
  });

  it('рисует artifact-бейдж на produced-записях и не рисует на прочих', () => {
    render(
      <ChangedFilesList
        changes={[
          { path: 'src/demo/Sample.java', status: 'modified', produced: true },
          { path: 'docs/other.md', status: 'modified', produced: false },
        ]}
        selectedPath={null}
        onSelect={() => {}}
      />,
    );
    const artifactRow = screen.getByText('src/demo/Sample.java').closest('button');
    expect(artifactRow).not.toBeNull();
    expect(within(artifactRow as HTMLElement).getByText(/artifact/i)).toBeInTheDocument();
    const plainRow = screen.getByText('docs/other.md').closest('button');
    expect(plainRow).not.toBeNull();
    expect(within(plainRow as HTMLElement).queryByText(/artifact/i)).toBeNull();
  });
});
});

describe('CodeFileTree.test', () => {
function makeDataSource(nodes: CodeTreeData['nodes']): DataSourceAdapter {
  return {
    fullTree: true,
    loadChanges: () => Promise.resolve({}),
    loadDiff: () => Promise.resolve({}),
    loadFile: () => Promise.resolve({}),
    loadTree: () => Promise.resolve({ workspace_ready: true, nodes }),
  } as DataSourceAdapter;
}

describe('CodeFileTree', () => {
  it('рисует artifact-бейдж на produced-узлах и не рисует на прочих', async () => {
    const dataSource = makeDataSource([
      { name: 'Sample.java', path: 'src/demo/Sample.java', kind: 'file', produced: true },
      { name: 'other.md', path: 'docs/other.md', kind: 'file', produced: false },
    ]);
    render(<CodeFileTree dataSource={dataSource} onSelectFile={() => {}} />);

    const artifactRow = (await screen.findByText('Sample.java')).closest('.code-tree-node-title');
    expect(artifactRow).not.toBeNull();
    expect(within(artifactRow as HTMLElement).getByText(/artifact/i)).toBeInTheDocument();

    const plainRow = screen.getByText('other.md').closest('.code-tree-node-title');
    expect(plainRow).not.toBeNull();
    expect(within(plainRow as HTMLElement).queryByText(/artifact/i)).toBeNull();
  });

  it('рендерит .hgsdlc записи без клиентской фильтрации', async () => {
    const dataSource = makeDataSource([
      { name: '.hgsdlc', path: '.hgsdlc', kind: 'dir', produced: false },
    ]);
    render(<CodeFileTree dataSource={dataSource} onSelectFile={() => {}} />);
    expect(await screen.findByText('.hgsdlc')).toBeInTheDocument();
  });
});
});

describe('CodeChangesWorkbench.commentFilter.test', () => {
const context: CodeSelectionContext = { repositoryAlias: 'backend', filePath: 'src/a.ts', baseSha: 'a', headSha: 'b', diffSide: 'HEAD', selectedText: 'new',
  range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4 } };
function source(changes: CodeChange[], repositories?: Array<{ alias: string; changes: CodeChange[] }>): DataSourceAdapter {
  return { fullTree: false, loadChanges: async () => ({ changes, repositories, files_changed: changes.length }), loadTree: async () => ({ nodes: [] }),
    loadDiff: async () => ({ original_content: 'old', modified_content: 'new', patch: 'p' }), loadFile: async () => ({ content: 'new' }) };
}
const filterName = /files with comments|gate.review.comments.filesWithComments/i;
describe('commented file presentation filter', () => {
  it('keeps commented files accessible when a takeover checkpoint removes them from the diff', async () => {
    const other = { path: 'frontend/other.ts', repo_alias: 'frontend' };
    const ds = source([other], [{ alias: 'frontend', changes: [other] }]);
    const loadDiff = vi.spyOn(ds, 'loadDiff');
    render(<CodeChangesWorkbench dataSource={ds} commentContexts={[context]} inlineThreads={[
      { id: 'saved', context, retainOnChange: true, content: 'Saved discussion' },
    ]} />);
    await screen.findByText('frontend');
    fireEvent.click(screen.getByRole('checkbox', { name: filterName }));
    const files = screen.getByRole('region', { name: 'Files' });
    fireEvent.click(within(files).getByTitle('backend/src/a.ts'));
    await waitFor(() => expect(loadDiff).toHaveBeenCalledWith('backend/src/a.ts'));
    expect(within(files).queryByText('frontend')).not.toBeInTheDocument();
  });
  it('filters identical relative paths by repository in both flat files and repository groups', async () => {
    const backend = { path: 'src/a.ts', repo_alias: 'backend', repo_path: 'src/a.ts', status: 'modified' };
    const frontend = { path: 'src/a.ts', repo_alias: 'frontend', repo_path: 'src/a.ts', status: 'modified' };
    const ds = source([backend, frontend], [{ alias: 'backend', changes: [backend] }, { alias: 'frontend', changes: [frontend] }]);
    render(<CodeChangesWorkbench dataSource={ds} commentContexts={[context]} />);
    await screen.findByText('backend');
    fireEvent.click(screen.getByRole('checkbox', { name: filterName }));
    const files = screen.getByRole('region', { name: 'Files' });
    expect(within(files).getByText('backend')).toBeInTheDocument();
    expect(within(files).queryByText('frontend')).not.toBeInTheDocument();
    expect(within(files).getAllByTitle('src/a.ts')).toHaveLength(1);
  });
  it('keeps automatic viewed progress independent from the filtered file list, including discussion navigation', async () => {
    const ds = source([{ path: 'backend/src/a.ts', status: 'modified' }, { path: 'frontend/src/a.ts', status: 'modified' }]);
    const onViewedChange = vi.fn();
    const { rerender } = render(<CodeChangesWorkbench dataSource={ds} viewedTracking onViewedChange={onViewedChange} commentContexts={[context]} />);
    fireEvent.click(await screen.findByText('backend/src/a.ts'));
    fireEvent.click(screen.getByRole('checkbox', { name: filterName }));
    expect(screen.queryByText('frontend/src/a.ts')).not.toBeInTheDocument();
    rerender(<CodeChangesWorkbench dataSource={ds} viewedTracking onViewedChange={onViewedChange} commentContexts={[context]} jumpTo={{ ...context, repositoryAlias: 'frontend' }} />);
    await waitFor(() => expect(onViewedChange.mock.calls.at(-1)).toEqual([['backend/src/a.ts', 'frontend/src/a.ts'], 2]));
    expect(screen.getByRole('region', { name: 'Files' })).toBeVisible();
  });
  it('matches alternate metadata and exact workspace paths, excluding suffix collisions', async () => {
    const ds = source([{ path: 'one', repository_alias: 'backend', file_path: 'src/a.ts' },
      { path: 'two', repo_alias: 'frontend', repo_path: 'src/a.ts' }, { path: 'vendor/backend/src/a.ts' },
      { path: 'backend/src/a.ts.extra' }, { path: 'workspace', workspace_path: 'backend/src/a.ts' }]);
    render(<CodeChangesWorkbench dataSource={ds} commentContexts={[context]} />);
    await screen.findByText('one'); fireEvent.click(screen.getByRole('checkbox', { name: filterName }));
    expect(screen.getByText('one')).toBeInTheDocument(); expect(screen.getByText('workspace')).toBeInTheDocument();
    expect(screen.queryByText('two')).not.toBeInTheDocument(); expect(screen.queryByText('vendor/backend/src/a.ts')).not.toBeInTheDocument();
    expect(screen.queryByText('backend/src/a.ts.extra')).not.toBeInTheDocument();
  });
  it('keeps the files pane visible above a usable editor on narrow approval screens', async () => {
    const width = vi.spyOn(HTMLElement.prototype, 'clientWidth', 'get').mockReturnValue(390);
    const ds = source([{ path: 'backend/src/a.ts' }]);
    render(<CodeChangesWorkbench dataSource={ds} commentContexts={[context]} />);
    await screen.findByText('backend/src/a.ts');
    const files = screen.getByRole('region', { name: 'Files' });
    expect(files).toBeVisible(); expect(files).toHaveStyle({ width: '100%' });
    expect(files.parentElement).toHaveStyle({ flexDirection: 'column' });
    width.mockRestore();
  });
  it('shows no comment filter without the opt-in and handles empty comment contexts', async () => {
    const ds = source([{ path: 'backend/src/a.ts' }]);
    const { rerender } = render(<CodeChangesWorkbench dataSource={ds} />);
    await screen.findByText('backend/src/a.ts'); expect(screen.queryByRole('checkbox')).not.toBeInTheDocument();
    rerender(<CodeChangesWorkbench dataSource={ds} commentContexts={[]} />);
    fireEvent.click(screen.getByRole('checkbox', { name: filterName }));
    expect(screen.queryByText('backend/src/a.ts')).not.toBeInTheDocument();
  });
});
});

describe('CodeChangesWorkbench.gateCaps.test', () => {
// Мок DiffEditor "отражает" полученные onMount/options пропы в data-атрибуты, чтобы тест мог
// поймать регресс, при котором decorations/onContextMenu не доходят до diff-режима DiffViewer.
// Мок НЕ реализует реальный Monaco getModifiedEditor()/deltaDecorations — настоящая отрисовка
// glyph'ов верифицируется в браузере, см. отчёт p4-diff-decorations-fix-report.md.




function makeDataSource(): DataSourceAdapter {
  return {
    fullTree: false,
    loadChanges: vi.fn().mockResolvedValue({
      changes: [
        { path: 'docs/spec.md', status: 'modified', added: 1, removed: 0, binary: false },
        { path: 'src/other.js', status: 'modified', added: 2, removed: 1, binary: false },
      ],
      files_changed: 2,
      added: 3,
      removed: 1,
      diff_base: 'HEAD',
      truncated: false,
    }),
    loadTree: vi.fn().mockResolvedValue({ nodes: [] }),
    loadDiff: vi.fn().mockResolvedValue({ patch: '', original_content: 'a', modified_content: 'b' }),
    loadFile: vi.fn().mockResolvedValue({ content: 'hello', language: 'markdown' }),
  } as DataSourceAdapter;
}

// Дубль DiffEditor из исходного мока @monaco-editor/react: onMount отдаёт минимальный фейковый
// редактор (guard'ится наличием методов), data-has-decorations отражает glyphMargin.
const GateCapsDiffEditor = ({ onMount, options }: {
  onMount?: (editor: {
    getModifiedEditor: () => {
      getModel: () => null;
      getSelection: () => null;
      deltaDecorations: (_old: unknown[], decos: unknown[]) => unknown[];
    };
  }) => void;
  options?: { glyphMargin?: boolean };
}) => {
  const hasGlyphMargin = !!options?.glyphMargin;
  if (onMount) {
    onMount({
      getModifiedEditor: () => ({
        getModel: () => null,
        getSelection: () => null,
        deltaDecorations: (_old, decos) => decos,
      }),
    });
  }
  return <div data-testid="diff-editor" data-has-decorations={String(hasGlyphMargin)} />;
};

beforeEach(() => {
  monacoMock.DiffEditor = GateCapsDiffEditor as unknown as ComponentType<Record<string, unknown>>;
});

describe('CodeChangesWorkbench gate capabilities', () => {
  let ds: DataSourceAdapter;
  beforeEach(() => {
    ds = makeDataSource();
  });

  it('filterPaths ограничивает список только editable-путями', async () => {
    render(
      <CodeChangesWorkbench dataSource={ds} editMode="buffered" filterPaths={['docs/spec.md']} />,
    );
    expect(await screen.findByText('docs/spec.md')).toBeInTheDocument();
    expect(screen.queryByText('src/other.js')).not.toBeInTheDocument();
  });

  it('без filterPaths показывает все файлы (обратная совместимость вкладки Code)', async () => {
    render(<CodeChangesWorkbench dataSource={ds} />);
    expect(await screen.findByText('docs/spec.md')).toBeInTheDocument();
    expect(await screen.findByText('src/other.js')).toBeInTheDocument();
  });

  it('по умолчанию editPolicy=all: buffered-редактор остаётся редактируемым без editable-ограничений', async () => {
    render(<CodeChangesWorkbench dataSource={ds} editMode="buffered" />);
    fireEvent.click(await screen.findByText('src/other.js'));
    fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
    await waitFor(() =>
      expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('false'),
    );
  });

  it('editablePaths: объявленный артефакт редактируем, а не-объявленный файл read-only', async () => {
    render(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        editPolicy="editable-only"
        editablePaths={['docs/spec.md']}
        actionPaths={['docs/spec.md']}
      />,
    );
    // action-файл из editablePaths открывается в Source и редактируем
    fireEvent.click(await screen.findByText('docs/spec.md'));
    await waitFor(() =>
      expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('false'),
    );

    // файл вне editablePaths — read-only (для ознакомления)
    fireEvent.click(await screen.findByText('src/other.js'));
    fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
    await waitFor(() =>
      expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('true'),
    );
  });

  it('editablePaths: optional editable visual artifact тоже открывается сразу в редактируемом Source', async () => {
    vi.mocked(ds.loadChanges).mockResolvedValueOnce({
      changes: [
        {
          path: 'docs/demo/diagram.mmd',
          status: 'artifact',
          added: 0,
          removed: 0,
          binary: false,
          is_artifact: true,
        },
      ],
      files_changed: 1,
      added: 0,
      removed: 0,
      diff_base: 'HEAD',
      truncated: false,
    });
    vi.mocked(ds.loadFile).mockResolvedValueOnce({ content: 'sequenceDiagram\n', language: 'plaintext' });

    render(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        editPolicy="editable-only"
        editableTab
        editablePaths={['docs/demo/diagram.mmd']}
        actionPaths={[]}
        resolveChangeOpenMode={({ panel }) => (panel === 'editable' ? 'file' : 'diff')}
      />,
    );

    fireEvent.click(await screen.findByText('docs/demo/diagram.mmd'));

    await waitFor(() => expect(ds.loadFile).toHaveBeenCalledWith('docs/demo/diagram.mmd'));
    expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('false');
    expect(screen.queryByTestId('file-preview')).toBeNull();
  });

  it('editPolicy=none делает approval/source read-only даже в buffered-режиме', async () => {
    render(
      <CodeChangesWorkbench dataSource={ds} editMode="buffered" editPolicy="none" />,
    );

    fireEvent.click(await screen.findByText('docs/spec.md'));
    fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
    await waitFor(() =>
      expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('true'),
    );
  });

  it('viewedTracking: onViewedChange зовётся при выборе файла', async () => {
    const onViewedChange = vi.fn();
    render(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        filterPaths={['docs/spec.md']}
        viewedTracking
        onViewedChange={onViewedChange}
      />,
    );
    fireEvent.click(await screen.findByText('docs/spec.md'));
    await waitFor(() => expect(onViewedChange).toHaveBeenCalled());
    const lastCall = onViewedChange.mock.calls.at(-1);
    expect(lastCall).toBeDefined();
    const [viewedPaths, total] = lastCall!;
    expect(viewedPaths).toContain('docs/spec.md');
    expect(total).toBe(1);
  });

  it('onSelectPath уведомляет наружу о выбранном файле', async () => {
    const onSelectPath = vi.fn();
    render(
      <CodeChangesWorkbench dataSource={ds} editMode="buffered" onSelectPath={onSelectPath} />,
    );
    fireEvent.click(await screen.findByText('docs/spec.md'));
    await waitFor(() => expect(onSelectPath).toHaveBeenCalledWith('docs/spec.md'));
  });

  it('decorations/contextMenu/forms прокидываются в FileEditorPane', async () => {
    const decorations = [{ startLineNumber: 1, message: 'rework' }];
    const contextMenu = vi.fn();
    render(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        decorations={decorations}
        contextMenu={contextMenu}
        forms
      />,
    );
    fireEvent.click(await screen.findByText('docs/spec.md'));
    expect(await screen.findByTestId('diff-editor')).toBeInTheDocument();
  });

  it('decorations/onContextMenu доходят до diff-режима DiffViewer (регресс: было только в file-режиме)', async () => {
    const decorations = [{ startLineNumber: 2, message: 'rework' }];
    const contextMenu = vi.fn();
    render(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        decorations={decorations}
        contextMenu={contextMenu}
      />,
    );
    fireEvent.click(await screen.findByText('docs/spec.md'));
    const diffEditor = await screen.findByTestId('diff-editor');
    expect(diffEditor.getAttribute('data-has-decorations')).toBe('true');
    fireEvent.contextMenu(diffEditor.parentElement!);
    const reworkButton = await screen.findByRole('button', { name: /request rework/i });
    fireEvent.click(reworkButton);
    expect(contextMenu).toHaveBeenCalled();
  });

  it('focusPath: авто-открывает файл на загрузке и засчитывает его просмотренным (viewedTracking)', async () => {
    const onViewedChange = vi.fn();
    render(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        viewedTracking
        onViewedChange={onViewedChange}
        focusPath="docs/spec.md"
      />,
    );
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('docs/spec.md'));
    await waitFor(() => {
      expect(onViewedChange).toHaveBeenCalled();
      const lastCall = onViewedChange.mock.calls.at(-1);
      expect(lastCall).toBeDefined();
      const [viewedPaths] = lastCall!;
      expect(viewedPaths).toContain('docs/spec.md');
    });
  });

  it('focusPath: повторная загрузка changes (refreshKey) не перевыбирает файл поверх ручного выбора', async () => {
    const { rerender } = render(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        focusPath="docs/spec.md"
        refreshKey={0}
      />,
    );
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('docs/spec.md'));
    fireEvent.click(await screen.findByText('src/other.js'));
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('src/other.js'));
    vi.mocked(ds.loadDiff).mockClear();
    rerender(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        focusPath="docs/spec.md"
        refreshKey={1}
      />,
    );
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('src/other.js'));
    expect(ds.loadDiff).not.toHaveBeenCalledWith('docs/spec.md');
  });

  it('без focusPath (default undefined) поведение не меняется — ничего не открывается сама собой', async () => {
    render(<CodeChangesWorkbench dataSource={ds} />);
    await screen.findByText('docs/spec.md');
    expect(ds.loadDiff).not.toHaveBeenCalled();
    expect(ds.loadFile).not.toHaveBeenCalled();
  });

  it('human gates: untracked change opens Source, while modified keeps Diff', async () => {
    vi.mocked(ds.loadChanges).mockResolvedValueOnce({
      changes: [
        { path: 'docs/new-spec.md', status: 'untracked', added: 12, removed: 0, binary: false },
        { path: 'src/other.js', status: 'modified', added: 2, removed: 1, binary: false },
      ],
      files_changed: 2,
      added: 14,
      removed: 1,
      diff_base: 'HEAD',
      truncated: false,
    });
    render(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        resolveChangeOpenMode={({ change, panel }) => {
          if (panel === 'editable') return 'file';
          return change?.status === 'modified' ? 'diff' : 'file';
        }}
      />,
    );

    fireEvent.click(await screen.findByText('docs/new-spec.md'));
    await waitFor(() => expect(ds.loadFile).toHaveBeenCalledWith('docs/new-spec.md'));
    expect(ds.loadDiff).not.toHaveBeenCalledWith('docs/new-spec.md');

    fireEvent.click(await screen.findByText('src/other.js'));
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('src/other.js'));
  });

  it('human_input: Editable section opens Source immediately even for modified editable file', async () => {
    render(
      <CodeChangesWorkbench
        dataSource={ds}
        editMode="buffered"
        editableTab
        editablePaths={['docs/spec.md']}
        resolveChangeOpenMode={({ panel, change }) => {
          if (panel === 'editable') return 'file';
          return change?.status === 'modified' ? 'diff' : 'file';
        }}
      />,
    );

    fireEvent.click(await screen.findByText('docs/spec.md'));
    await waitFor(() => expect(ds.loadFile).toHaveBeenCalledWith('docs/spec.md'));
    expect(ds.loadDiff).not.toHaveBeenCalledWith('docs/spec.md');
  });
});
});

describe('CodeChangesWorkbench.reviewContext.test', () => {
// Дубль DiffViewer из исходного относительного мока './DiffViewer': кнопка «Select <repo>»
// эмулирует контекстное меню выделения с заморозкой ревизии/стороны.
const WorkbenchDiffViewerStub = ({ revisionContext, onContextMenu, mode }: DiffViewerProps) => (
  <button onClick={() => onContextMenu?.({ x: 1, y: 2,
    selectedText: 'old', range: selectionContext.range, selectionContext: revisionContext ? { ...revisionContext, diffSide: mode === 'file' ? 'HEAD' : 'BASE',
      selectedText: 'old', range: selectionContext.range } : undefined })}>Select {revisionContext?.repositoryAlias || 'missing'}</button>
);
beforeEach(() => {
  diffViewerMock.Component = WorkbenchDiffViewerStub;
});
beforeEach(() => {
  vi.mocked(apiRequest).mockReset();
  vi.mocked(apiRequest).mockImplementation(async (path) => {
    if (path.endsWith('/changes')) return { git_changes: [{ path: 'backend/src/a.ts', status: 'modified' }, { path: 'frontend/src/a.ts', status: 'modified' }] };
    const repository = path.includes('frontend%2F') ? 'frontend' : 'backend';
    return { repository_alias: repository, file_path: 'src/a.ts', base_sha: 'a'.repeat(40), head_sha: 'b'.repeat(40),
      original_content: repository === 'backend' ? 'old' : 'other', modified_content: 'new', patch: 'p', is_working_tree: true };
  });
});

it.each(['Source', 'Patch', 'Inline'])('opens a same-file discussion in Diff from %s without polling forcing it again', async (mode) => {
  const dataSource = createGateCodeDataSource('gate-1');
  const onVisibleDiffContext = vi.fn();
  const { rerender } = render(<CodeChangesWorkbench dataSource={dataSource} onVisibleDiffContext={onVisibleDiffContext} />);
  fireEvent.click(await screen.findByText('backend/src/a.ts'));
  await screen.findByRole('button', { name: 'Select backend' });
  fireEvent.click(screen.getByRole('radio', { name: mode }));
  const jumpTo = { ...selectionContext };
  rerender(<CodeChangesWorkbench dataSource={dataSource} onVisibleDiffContext={onVisibleDiffContext} jumpTo={jumpTo} />);
  await waitFor(() => expect(screen.getByRole('radio', { name: 'Diff' }).closest('label')).toHaveClass('ant-segmented-item-selected'), { timeout: 1000 });
  await waitFor(() => expect(onVisibleDiffContext.mock.calls.at(-1)?.[0]?.visibleSides).toEqual(['BASE', 'HEAD']), { timeout: 1000 });
  expect(screen.getByRole('radio', { name: mode === 'Inline' ? 'Inline' : 'Side by side' }).closest('label')).toHaveClass('ant-segmented-item-selected');
  fireEvent.click(screen.getByRole('radio', { name: 'Source' }));
  rerender(<CodeChangesWorkbench dataSource={dataSource} onVisibleDiffContext={onVisibleDiffContext} jumpTo={jumpTo} refreshKey={1} />);
  await waitFor(() => expect(onVisibleDiffContext.mock.calls.at(-1)?.[0]?.visibleSides).toEqual(['HEAD']));
  expect(screen.getByRole('radio', { name: 'Source' }).closest('label')).toHaveClass('ant-segmented-item-selected');
  rerender(<CodeChangesWorkbench dataSource={dataSource} onVisibleDiffContext={onVisibleDiffContext} jumpTo={{ ...jumpTo }} refreshKey={1} />);
  await waitFor(() => expect(screen.getByRole('radio', { name: 'Diff' }).closest('label')).toHaveClass('ant-segmented-item-selected'), { timeout: 1000 });
});

it('does not activate a cleared discussion request after the target finishes loading', async () => {
  let finish!: (value: unknown) => void;
  const pending = new Promise(resolve => { finish = resolve; });
  vi.mocked(apiRequest).mockImplementation(async path => path.endsWith('/changes')
    ? { git_changes: [{ path: 'backend/src/a.ts', status: 'modified' }] } : pending);
  const dataSource = createGateCodeDataSource('gate-2');
  const props = { dataSource, editMode: 'buffered' as const, actionPaths: ['backend/src/a.ts'] };
  const { rerender } = render(<CodeChangesWorkbench {...props} jumpTo={selectionContext} />);
  await screen.findByText('backend/src/a.ts');
  rerender(<CodeChangesWorkbench {...props} jumpTo={null} />);
  await act(async () => finish({ repository_alias: 'backend', file_path: 'src/a.ts',
    base_sha: 'a'.repeat(40), head_sha: 'b'.repeat(40), original_content: 'old', modified_content: 'new', patch: 'diff' }));
  await screen.findByRole('button', { name: 'Select backend' });
  expect(screen.getByRole('radio', { name: 'Source' }).closest('label')).toHaveClass('ant-segmented-item-selected');
});
describe('concrete diff metadata across the workbench', () => {
  it('reveals an out-of-context Run artifact when following its discussion', async () => {
    const report = '.hgsdlc/nodes/final/attempt-2/report.md';
    const draft = '.hgsdlc/nodes/draft/attempt-1/report.md';
    const artifactContext = { workspace_path: draft, content_sha256: 'a'.repeat(64) };
    vi.mocked(apiRequest).mockImplementation(async path => path.endsWith('/changes')
      ? { git_changes: [], run_scope_changes: [{ path: draft }, { path: report }] }
      : { artifact_context: artifactContext, modified_content: 'old' });
    const context = { contextType: 'RUN_ARTIFACT' as const, artifactContext, sourceKey: 'gate:gate-1', diffSide: 'HEAD' as const,
      range: selectionContext.range, selectedText: 'old' };
    const props = { dataSource: createGateCodeDataSource('gate-1'), defaultPanel: 'run' as const,
      runScopeTab: true, reviewArtifacts: [{ path: report, required: true }] };
    const { rerender } = render(<CodeChangesWorkbench {...props} />);
    const files = within(screen.getByRole('region', { name: 'Files' }));
    await files.findByText(report);
    expect(files.queryByText(draft)).toBeNull();
    rerender(<CodeChangesWorkbench {...props} jumpTo={context} />);
    expect(files.getByRole('checkbox', { name: 'All Run artifacts' })).toBeChecked();
    expect(files.getByText(draft)).toBeInTheDocument();
  });

  it('opens artifact jumps in Artifacts Source without fabricating Changes entries', async () => {
    const path = '.hgsdlc/nodes/report/attempt-1/report.md';
    const artifactContext = { workspace_path: path, content_sha256: 'a'.repeat(64) };
    vi.mocked(apiRequest).mockImplementation(async value => value.endsWith('/changes')
      ? { git_changes: [], run_scope_changes: [{ path, status: 'present' }] }
      : { artifact_context: artifactContext, modified_content: 'old' });
    const context = { contextType: 'RUN_ARTIFACT' as const, artifactContext, sourceKey: 'gate:gate-1', diffSide: 'HEAD' as const,
      range: selectionContext.range, selectedText: 'old' };
    render(<CodeChangesWorkbench dataSource={createGateCodeDataSource('gate-1')} runScopeTab jumpTo={context}
      inlineThreads={[{ id: 'artifact-thread', context, retainOnChange: true, content: 'artifact discussion' }]} />);
    await screen.findByRole('button', { name: 'Select missing' });
    expect(screen.getByRole('radio', { name: 'Artifacts' }).closest('label')).toHaveClass('ant-segmented-item-selected');
    expect(screen.getByRole('radio', { name: 'Source' }).closest('label')).toHaveClass('ant-segmented-item-selected');
    fireEvent.click(screen.getByRole('radio', { name: 'Changes' }));
    expect(screen.queryByText(`undefined/undefined`)).toBeNull();
    expect(within(screen.getByRole('region', { name: 'Files' })).queryByText(path)).toBeNull();
  });

  it('keeps identical repository-relative paths separate and propagates current context and frozen selection', async () => {
    const contextMenu = vi.fn(); const onVisibleDiffContext = vi.fn();
    render(<CodeChangesWorkbench dataSource={createGateCodeDataSource('gate-1')} contextMenu={contextMenu}
      contextMenuLabel="Add review comment" onVisibleDiffContext={onVisibleDiffContext} />);
    fireEvent.click(await screen.findByText('backend/src/a.ts'));
    fireEvent.click(await screen.findByRole('button', { name: 'Select backend' }));
    fireEvent.click(screen.getByRole('button', { name: 'Add review comment' }));
    expect(contextMenu.mock.calls[0]?.[0].selectionContext).toEqual(selectionContext);
    expect(onVisibleDiffContext.mock.calls.at(-1)?.[0]).toMatchObject({ repositoryAlias: 'backend', filePath: 'src/a.ts', originalContent: 'old' });
    fireEvent.click(screen.getByText('frontend/src/a.ts'));
    await screen.findByRole('button', { name: 'Select frontend' });
    await waitFor(() => expect(onVisibleDiffContext.mock.calls.at(-1)?.[0]).toMatchObject({ repositoryAlias: 'frontend', filePath: 'src/a.ts', originalContent: 'other' }));
  });
  it('does not advertise a jump context when an unchanged diff displays its empty placeholder', async () => {
    vi.mocked(apiRequest).mockImplementation(async (path) => path.endsWith('/changes')
      ? { git_changes: [{ path: 'backend/src/a.ts', status: 'modified' }] }
      : { repository_alias: 'backend', file_path: 'src/a.ts', base_sha: 'a'.repeat(40), head_sha: 'b'.repeat(40),
        original_content: 'old', modified_content: 'old', patch: '' });
    const onVisibleDiffContext = vi.fn();
    render(<CodeChangesWorkbench dataSource={createGateCodeDataSource('gate-1')} onVisibleDiffContext={onVisibleDiffContext} />);
    fireEvent.click(await screen.findByText('backend/src/a.ts'));
    await screen.findByRole('button', { name: 'Select backend' });
    expect(onVisibleDiffContext.mock.calls.at(-1)?.[0]).toBeNull();
  });

});

it('opens discussion file across repositories while file sidebar is collapsed', async () => {
  const dataSource = createGateCodeDataSource('gate-1');
  const { rerender } = render(<CodeChangesWorkbench dataSource={dataSource} />);
  fireEvent.click(await screen.findByText('backend/src/a.ts'));
  await screen.findByRole('button', { name: 'Select backend' });
  rerender(<CodeChangesWorkbench dataSource={dataSource} filesVisible={false} jumpTo={{ ...selectionContext, repositoryAlias: 'frontend' }} />);
  await screen.findByRole('button', { name: 'Select frontend' });
});

it('provides a full-width narrow file chooser that preserves the editor while choosing another file', async () => {
  const onFileOpened = vi.fn(); const dataSource = createGateCodeDataSource('gate-1');
  const { rerender } = render(<CodeChangesWorkbench dataSource={dataSource} filesOverlay onFileOpened={onFileOpened} />);
  const chooser = await screen.findByRole('region', { name: 'Files' });
  expect(chooser).toHaveStyle({ position: 'absolute', width: '100%' });
  fireEvent.click(await screen.findByText('frontend/src/a.ts'));
  await screen.findByRole('button', { name: 'Select frontend' });
  expect(onFileOpened).toHaveBeenCalledWith('frontend/src/a.ts');
  rerender(<CodeChangesWorkbench dataSource={dataSource} filesOverlay filesVisible={false} onFileOpened={onFileOpened} />);
  expect(screen.getByRole('button', { name: 'Select frontend' })).toBeInTheDocument();
});
});

describe('CodeChangesWorkbench.saveOnSwitch.test', () => {
function makeDs(): DataSourceAdapter {
  return {
    fullTree: false,
    loadChanges: vi.fn().mockResolvedValue({
      changes: [
        { path: 'a.js', status: 'modified' },
        { path: 'b.js', status: 'modified' },
      ],
      files_changed: 2,
      diff_base: 'HEAD',
    }),
    loadDiff: vi.fn().mockResolvedValue({ patch: '', original_content: 'x', modified_content: 'x' }),
    loadFile: vi.fn().mockResolvedValue({ content: 'x', hash: 'H1', language: 'javascript' }),
    saveFile: vi.fn().mockResolvedValue({ hash: 'H2' }),
  } as DataSourceAdapter;
}




async function editAndSwitch() {
  fireEvent.click(await screen.findByText('a.js'));
  fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
  fireEvent.change(await screen.findByTestId('editor'), { target: { value: 'EDITED' } });
  fireEvent.click(await screen.findByText('b.js'));
}

describe('CodeChangesWorkbench save-on-switch (direct-save)', () => {
  beforeEach(() => { auth.user.permissions = { run_list: true }; });
  it('accepts a discussion jump only after saving and preserves the draft after cancel or save failure', async () => {
    const ds = makeDs();
    vi.mocked(ds.loadDiff).mockImplementation(async () => ({ patch: 'diff', original_content: 'old', modified_content: 'new',
      repository_alias: 'backend', file_path: 'b.js', base_sha: 'a'.repeat(40), head_sha: 'b'.repeat(40) }));
    vi.mocked(ds.loadFile).mockResolvedValue({ content: 'new', hash: 'H1' });
    const { rerender } = render(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} />, { wrapper: PermissionModalProvider });
    fireEvent.click(await screen.findByText('a.js'));
    fireEvent.click(await screen.findByRole('radio', { name: 'Source' }));
    fireEvent.change(await screen.findByTestId('editor'), { target: { value: 'EDITED' } });
    const jumpTo = { ...selectionContext, filePath: 'b.js' };
    rerender(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} jumpTo={jumpTo} />);
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(screen.getByTestId('editor')).toHaveValue('EDITED');
    expect(ds.loadDiff).not.toHaveBeenCalledWith('b.js');
    vi.mocked(ds.saveFile!).mockRejectedValueOnce(new Error('save unavailable'));
    rerender(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} jumpTo={{ ...jumpTo }} />);
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Save' }));
    await screen.findByText(/save unavailable/);
    expect(screen.getByTestId('editor')).toHaveValue('EDITED');
    expect(ds.loadDiff).not.toHaveBeenCalledWith('b.js');
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('b.js'));
    await waitFor(() => expect(screen.getByRole('radio', { name: 'Diff' }).closest('label')).toHaveClass('ant-segmented-item-selected'));
  });
  it('opens a confirmation with the current dirty file', async () => {
    render(<CodeChangesWorkbench dataSource={makeDs()} editMode="direct-save" showFullTree={false} />, { wrapper: PermissionModalProvider });
    await editAndSwitch();
    expect(await screen.findByRole('dialog')).toHaveTextContent('a.js');
  });
  it('switches without a confirmation in buffered mode', async () => {
    const ds = makeDs();
    render(<CodeChangesWorkbench dataSource={ds} editMode="buffered" showFullTree={false} />, { wrapper: PermissionModalProvider });
    await editAndSwitch();
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('b.js'));
    expect(screen.queryByRole('dialog')).not.toBeInTheDocument();
  });
  it('cancel preserves the draft without opening the target file', async () => {
    const ds = makeDs();
    render(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} />, { wrapper: PermissionModalProvider });
    await editAndSwitch();
    fireEvent.click(await screen.findByRole('button', { name: 'Cancel' }));
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(screen.getByTestId('editor')).toHaveValue('EDITED');
    expect(ds.loadDiff).not.toHaveBeenCalledWith('b.js');
    expect(ds.saveFile).not.toHaveBeenCalled();
  });
  it('save persists the dirty file before opening the selected target', async () => {
    const ds = makeDs();
    render(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} />, { wrapper: PermissionModalProvider });
    await editAndSwitch();
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(ds.saveFile).toHaveBeenCalledWith('a.js', expect.objectContaining({ content: 'EDITED' })));
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('b.js'));
  });
  it('discard opens the target without saving', async () => {
    const ds = makeDs();
    render(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} />, { wrapper: PermissionModalProvider });
    await editAndSwitch();
    fireEvent.click(await screen.findByRole('button', { name: /discard edits/i }));
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('b.js'));
    expect(ds.saveFile).not.toHaveBeenCalled();
  });
  it('save failure keeps the draft and confirmation open', async () => {
    const ds = makeDs();
    vi.mocked(ds.saveFile!).mockRejectedValueOnce(new Error('conflict: stale'));
    render(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} />, { wrapper: PermissionModalProvider });
    await editAndSwitch();
    fireEvent.click(within(await screen.findByRole('dialog')).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(ds.saveFile).toHaveBeenCalledWith('a.js', expect.objectContaining({ content: 'EDITED' })));
    expect(screen.getByTestId('editor')).toHaveValue('EDITED');
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(ds.loadDiff).not.toHaveBeenCalledWith('b.js');
  });
  it('hides an open switch confirmation on denial and blocks save and discard until restored', async () => {
    const ds = makeDs();
    const View = () => <MemoryRouter><RequirePermission permission="run_list"><CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} /></RequirePermission></MemoryRouter>;
    const { rerender } = render(<View />);
    await editAndSwitch();
    const dialog = await screen.findByRole('dialog');
    await waitFor(() => expect(dialog).toBeVisible());
    const save = within(dialog).getByRole('button', { name: 'Save' });
    const discard = within(dialog).getByRole('button', { name: /discard edits/i });
    auth.user.permissions = {};
    rerender(<View />);
    expect(dialog).not.toBeVisible();
    fireEvent.click(save);
    fireEvent.click(discard);
    await act(async () => {});
    expect(ds.saveFile).not.toHaveBeenCalled();
    expect(ds.loadDiff).not.toHaveBeenCalledWith('b.js');
    auth.user.permissions = { run_list: true };
    rerender(<View />);
    expect(screen.getByTestId('editor')).toHaveValue('EDITED');
    fireEvent.click(within(screen.getByRole('dialog')).getByRole('button', { name: 'Save' }));
    await waitFor(() => expect(ds.saveFile).toHaveBeenCalledWith('a.js', expect.objectContaining({ content: 'EDITED' })));
  });
});
});

describe('CodeChangesWorkbench.test', () => {
function makeDataSource(changes: Record<string, unknown>[]): DataSourceAdapter {
  return {
    fullTree: false,
    loadChanges: vi.fn().mockResolvedValue({
      changes,
      files_changed: changes.length,
      added: 0,
      removed: 0,
      diff_base: 'HEAD',
      truncated: false,
    }),
    loadTree: vi.fn().mockResolvedValue({ nodes: [] }),
    loadDiff: vi.fn().mockResolvedValue({ patch: '', original_content: 'a', modified_content: 'b' }),
    loadFile: vi.fn().mockResolvedValue({ content: 'hello', language: 'json' }),
  } as DataSourceAdapter;
}

describe('CodeChangesWorkbench editableTab (human_input Editable/Changes switcher)', () => {
  let ds: DataSourceAdapter;
  beforeEach(() => {
    ds = makeDataSource([
      { path: 'input/questionnaire.json', status: 'M', added: 1, removed: 0, binary: false },
      { path: 'src/other.java', status: 'M', added: 2, removed: 1, binary: false },
    ]);
  });

  it('human_input: Editable по умолчанию показывает только editable-файлы, Changes — только non-editable', async () => {
    render(
      <CodeChangesWorkbench
        dataSource={ds}
        editableTab
        editablePaths={['input/questionnaire.json']}
      />,
    );
    // Editable активна по умолчанию: виден questionnaire, не виден other.
    expect(await screen.findByText('input/questionnaire.json')).toBeInTheDocument();
    expect(screen.queryByText('src/other.java')).not.toBeInTheDocument();

    // переключаемся на Changes → editable скрыт, остаются только прочие изменения
    fireEvent.click(screen.getByText(/^Changes/));
    expect(await screen.findByText('src/other.java')).toBeInTheDocument();
    await waitFor(() =>
      expect(screen.queryByText('input/questionnaire.json')).not.toBeInTheDocument(),
    );
  });

  it('editable становится дефолтом, даже если editablePaths подгрузились async (после mount)', async () => {
    const { rerender } = render(
      <CodeChangesWorkbench dataSource={ds} editableTab editablePaths={[]} />,
    );
    // Пока editablePaths пустые — табы Editable нет, показаны все изменения.
    expect(await screen.findByText('src/other.java')).toBeInTheDocument();

    // editablePaths подгрузились после монтирования.
    rerender(
      <CodeChangesWorkbench
        dataSource={ds}
        editableTab
        editablePaths={['input/questionnaire.json']}
      />,
    );
    // Теперь Editable должен стать активным по умолчанию: other скрыт.
    expect(await screen.findByText('input/questionnaire.json')).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByText('src/other.java')).not.toBeInTheDocument());
  });

  it('не переопределяет ручной выбор Changes при повторных рендерах', async () => {
    const { rerender } = render(
      <CodeChangesWorkbench
        dataSource={ds}
        editableTab
        editablePaths={['input/questionnaire.json']}
      />,
    );
    await screen.findByText('input/questionnaire.json');
    // Пользователь вручную переключился на Changes.
    fireEvent.click(screen.getByText(/^Changes/));
    expect(await screen.findByText('src/other.java')).toBeInTheDocument();
    // Повторный рендер (напр. поллинг) не возвращает на Editable.
    rerender(
      <CodeChangesWorkbench
        dataSource={ds}
        editableTab
        editablePaths={['input/questionnaire.json']}
      />,
    );
    expect(await screen.findByText('src/other.java')).toBeInTheDocument();
  });

  it('без editableTab поведение не меняется (нет таба Editable)', async () => {
    const single = makeDataSource([{ path: 'a.js', status: 'M', added: 1, removed: 0, binary: false }]);
    render(<CodeChangesWorkbench dataSource={single} />);
    await screen.findByText('a.js');
    expect(screen.queryByText(/^Editable/)).not.toBeInTheDocument();
  });

  it('human_input с .hgsdlc-артефактом: Editable показывает только текущий gate artifact, Changes — sibling changes', async () => {
    const hgsdlcDs = makeDataSource([
      {
        path: '.hgsdlc/nodes/ai-clarifying-questions/attempt-1/questions.md',
        status: 'untracked',
        added: 114,
        removed: 0,
        binary: false,
      },
      {
        path: '.hgsdlc/nodes/human-answer-questions/attempt-1/questions.md',
        status: 'artifact',
        added: 0,
        removed: 0,
        binary: false,
        is_artifact: true,
      },
    ]);
    render(
      <CodeChangesWorkbench
        dataSource={hgsdlcDs}
        editableTab
        editablePaths={['.hgsdlc/nodes/human-answer-questions/attempt-1/questions.md']}
      />,
    );

    expect(
      await screen.findByText('.hgsdlc/nodes/human-answer-questions/attempt-1/questions.md'),
    ).toBeInTheDocument();
    expect(
      screen.queryByText('.hgsdlc/nodes/ai-clarifying-questions/attempt-1/questions.md'),
    ).not.toBeInTheDocument();

    fireEvent.click(screen.getByText(/^Changes/));
    expect(
      await screen.findByText('.hgsdlc/nodes/ai-clarifying-questions/attempt-1/questions.md'),
    ).toBeInTheDocument();
    await waitFor(() =>
      expect(
        screen.queryByText('.hgsdlc/nodes/human-answer-questions/attempt-1/questions.md'),
      ).not.toBeInTheDocument(),
    );
  });

  it('human_approval: Artifacts tab shows run-scope artifacts separately from git changes', async () => {
    const runDs: DataSourceAdapter = {
      fullTree: false,
      loadChanges: vi.fn().mockResolvedValue({
        changes: [{ path: 'src/App.java', status: 'modified', added: 1, removed: 0, binary: false }],
        run_changes: [
          { path: '.hgsdlc/nodes/ai/attempt-1/report.md', status: 'present', is_run_scope: true },
        ],
        files_changed: 1,
        added: 1,
        removed: 0,
        diff_base: 'HEAD',
        truncated: false,
      }),
      loadTree: vi.fn().mockResolvedValue({ nodes: [] }),
      loadDiff: vi
        .fn()
        .mockResolvedValue({ patch: '', original_content: '', modified_content: '' }),
      loadFile: vi.fn().mockResolvedValue({ content: 'report', language: 'markdown' }),
    } as DataSourceAdapter;

    render(<CodeChangesWorkbench dataSource={runDs} runScopeTab />);

    expect(await screen.findByText('src/App.java')).toBeInTheDocument();
    expect(
      screen.queryByText('.hgsdlc/nodes/ai/attempt-1/report.md'),
    ).not.toBeInTheDocument();
    expect(screen.getByText('Artifacts')).toBeInTheDocument();

    fireEvent.click(screen.getByText('Artifacts'));
    expect(
      await screen.findByText('.hgsdlc/nodes/ai/attempt-1/report.md'),
    ).toBeInTheDocument();
    await waitFor(() => expect(screen.queryByText('src/App.java')).not.toBeInTheDocument());
  });

  it('human_approval: defaults to Artifacts tab when only run-scope artifacts are present', async () => {
    const runDs: DataSourceAdapter = {
      fullTree: false,
      loadChanges: vi.fn().mockResolvedValue({
        changes: [],
        run_changes: [
          { path: '.hgsdlc/nodes/ai/attempt-1/report.md', status: 'present', is_run_scope: true },
        ],
        files_changed: 0,
        added: 0,
        removed: 0,
        diff_base: 'HEAD',
        truncated: false,
      }),
      loadTree: vi.fn().mockResolvedValue({ nodes: [] }),
      loadDiff: vi
        .fn()
        .mockResolvedValue({ patch: '', original_content: '', modified_content: '' }),
      loadFile: vi.fn().mockResolvedValue({ content: 'report', language: 'markdown' }),
    } as DataSourceAdapter;

    render(<CodeChangesWorkbench dataSource={runDs} runScopeTab defaultPanel="auto" />);

    expect(
      await screen.findByText('.hgsdlc/nodes/ai/attempt-1/report.md'),
    ).toBeInTheDocument();
    await waitFor(
      () =>
        expect(runDs.loadFile).toHaveBeenCalledWith('.hgsdlc/nodes/ai/attempt-1/report.md'),
      { timeout: 500 },
    );
    expect(screen.getByText('Changes')).toBeInTheDocument();
  });

  it('human_approval: clicking a deleted run-scope entry shows an explicit deletion placeholder', async () => {
    const deletedPath = '.hgsdlc/nodes/ai/attempt-1/removed.md';
    const runDs: DataSourceAdapter = {
      fullTree: false,
      loadChanges: vi.fn().mockResolvedValue({
        changes: [],
        run_changes: [
          { path: deletedPath, status: 'deleted', is_run_scope: true },
        ],
        files_changed: 1,
        added: 0,
        removed: 0,
        diff_base: 'HEAD',
        truncated: false,
      }),
      loadDiff: vi.fn().mockResolvedValue({
        patch: '', original_content: '', modified_content: '', deleted: true,
      }),
      loadFile: vi.fn().mockResolvedValue({ content: '', deleted: true }),
    } as DataSourceAdapter;

    render(<CodeChangesWorkbench dataSource={runDs} runScopeTab defaultPanel="run" />);

    fireEvent.click(await screen.findByText(deletedPath));
    await waitFor(() => expect(runDs.loadDiff).toHaveBeenCalledWith(deletedPath));
    expect(await screen.findByText('This run file was deleted. Historical content is not available.'))
      .toBeInTheDocument();
  });

  it('human_approval: Changes tab excludes run-scope-only files', async () => {
    const runDs: DataSourceAdapter = {
      fullTree: false,
      loadChanges: vi.fn().mockResolvedValue({
        changes: [],
        run_changes: [
          { path: '.hgsdlc/nodes/ai/attempt-1/report.md', status: 'present', is_run_scope: true },
        ],
        files_changed: 1,
        added: 0,
        removed: 0,
        diff_base: 'HEAD',
        truncated: false,
      }),
      loadTree: vi.fn().mockResolvedValue({ nodes: [] }),
      loadDiff: vi
        .fn()
        .mockResolvedValue({ patch: '', original_content: '', modified_content: '' }),
      loadFile: vi.fn().mockResolvedValue({ content: 'report', language: 'markdown' }),
    } as DataSourceAdapter;

    render(<CodeChangesWorkbench dataSource={runDs} runScopeTab defaultPanel="auto" />);

    expect(
      await screen.findByText('.hgsdlc/nodes/ai/attempt-1/report.md'),
    ).toBeInTheDocument();
    expect(screen.getByText('Changes')).toBeInTheDocument();
    expect(screen.getByText('Artifacts')).toBeInTheDocument();
  });

  it('human_approval: keeps Changes as default when both git changes and run artifacts are present', async () => {
    const runDs: DataSourceAdapter = {
      fullTree: false,
      loadChanges: vi.fn().mockResolvedValue({
        changes: [{ path: 'src/App.java', status: 'modified', added: 1, removed: 0, binary: false }],
        run_changes: [
          { path: '.hgsdlc/nodes/ai/attempt-1/report.md', status: 'present', is_run_scope: true },
        ],
        files_changed: 2,
        added: 1,
        removed: 0,
        diff_base: 'HEAD',
        truncated: false,
      }),
      loadTree: vi.fn().mockResolvedValue({ nodes: [] }),
      loadDiff: vi
        .fn()
        .mockResolvedValue({ patch: '', original_content: '', modified_content: '' }),
      loadFile: vi.fn().mockResolvedValue({ content: 'report', language: 'markdown' }),
    } as DataSourceAdapter;

    render(<CodeChangesWorkbench dataSource={runDs} runScopeTab defaultPanel="auto" />);

    expect(await screen.findByText('src/App.java')).toBeInTheDocument();
    expect(screen.getByText('Changes')).toBeInTheDocument();
    expect(screen.getByText('Artifacts')).toBeInTheDocument();
    expect(
      screen.queryByText('.hgsdlc/nodes/ai/attempt-1/report.md'),
    ).not.toBeInTheDocument();
  });

  it('human_approval: can autofocus a run-scope produced artifact', async () => {
    const runDs: DataSourceAdapter = {
      fullTree: false,
      loadChanges: vi.fn().mockResolvedValue({
        changes: [],
        run_changes: [
          { path: '.hgsdlc/nodes/ai/attempt-1/report.md', status: 'present', is_run_scope: true },
        ],
        files_changed: 0,
        added: 0,
        removed: 0,
        diff_base: 'HEAD',
        truncated: false,
      }),
      loadTree: vi.fn().mockResolvedValue({ nodes: [] }),
      loadDiff: vi
        .fn()
        .mockResolvedValue({ patch: '', original_content: '', modified_content: '' }),
      loadFile: vi.fn().mockResolvedValue({ content: 'report', language: 'markdown' }),
    } as DataSourceAdapter;

    render(
      <CodeChangesWorkbench
        dataSource={runDs}
        runScopeTab
        defaultPanel="auto"
        focusPath=".hgsdlc/nodes/ai/attempt-1/report.md"
        resolveChangeOpenMode={({ change }) =>
          change && (change as { is_run_scope?: boolean }).is_run_scope ? 'file' : 'diff'
        }
      />,
    );

    await waitFor(() =>
      expect(runDs.loadFile).toHaveBeenCalledWith('.hgsdlc/nodes/ai/attempt-1/report.md'),
    );
    expect(runDs.loadDiff).not.toHaveBeenCalledWith('.hgsdlc/nodes/ai/attempt-1/report.md');
  });
});
});

describe('DiffViewer.inlineThreads.test', () => {
// Дубли @monaco-editor/react из исходного мока: host-div'ы накапливают view-zones харнесса.
const InlineThreadsEditor = function MockEditor({ onMount }: { onMount: (editor: unknown) => void }) {
  const host = useRef<HTMLDivElement>(null);
  const mount = useRef(onMount);
  useEffect(() => { harness.head.host = host.current; mount.current(harness.head); }, []);
  return <div ref={host} className="view-zones" aria-hidden="true" data-testid="head" />;
};
const InlineThreadsDiffEditor = function MockDiffEditor({ onMount }: { onMount: (editor: unknown) => void }) {
  const base = useRef<HTMLDivElement>(null); const head = useRef<HTMLDivElement>(null);
  const mount = useRef(onMount);
  useEffect(() => { harness.base.host = base.current; harness.head.host = head.current;
    mount.current({ getOriginalEditor: () => harness.base, getModifiedEditor: () => harness.head, getLineChanges: () => harness.lineChanges }); }, []);
  return <><div ref={base} className="view-zones" aria-hidden="true" data-testid="base" /><div ref={head} className="view-zones" aria-hidden="true" data-testid="head" /></>;
};
beforeEach(() => {
  monacoMock.Editor = InlineThreadsEditor as unknown as ComponentType<Record<string, unknown>>;
  monacoMock.DiffEditor = InlineThreadsDiffEditor as unknown as ComponentType<Record<string, unknown>>;
});
const context: CodeSelectionContext = { repositoryAlias: 'backend', filePath: 'src/a.ts', baseSha: 'a', headSha: 'b', diffSide: 'BASE',
  selectedText: 'old', range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4 } };
const ProviderContext = createContext('missing');
function Thread() { return <button>{useContext(ProviderContext)}</button>; }
function StatefulThread() {
  const [expanded, setExpanded] = useState(false);
  return <><button onClick={() => setExpanded(true)}>Expand</button>{expanded && <input aria-label="Reply" defaultValue="" />}</>;
}
const defaults = { patch: 'patch', originalContent: 'old', modifiedContent: 'new', revisionContext: context };
beforeEach(() => {
  harness.base.text = 'old'; harness.head.text = 'new'; harness.observers = [];
  harness.lineChanges = [{ originalStartLineNumber: 1, originalEndLineNumber: 1, modifiedStartLineNumber: 1, modifiedEndLineNumber: 1 }];
  for (const editor of [harness.base, harness.head]) { editor.zones.clear(); editor.layouts = []; editor.deltaDecorations.mockClear(); }
  vi.stubGlobal('ResizeObserver', class {
    disconnect = vi.fn(); observe = vi.fn();
    constructor(callback: ResizeObserverCallback) { harness.observers.push({ callback, disconnect: this.disconnect }); }
  });
});
describe('inline code threads', () => {
  it('keeps thread pointer presses out of Monaco code hit testing', () => {
    render(<DiffViewer {...defaults} inlineThreads={[{ id: 'reply', context, content: <input aria-label="Reply pointer" /> }]} />);
    const mouse = vi.fn(); const pointer = vi.fn();
    screen.getByTestId('base').addEventListener('mousedown', mouse);
    screen.getByTestId('base').addEventListener('pointerdown', pointer);
    fireEvent.mouseDown(screen.getByRole('textbox', { name: 'Reply pointer' }));
    fireEvent.pointerDown(screen.getByRole('textbox', { name: 'Reply pointer' }));
    expect(mouse).not.toHaveBeenCalled();
    expect(pointer).not.toHaveBeenCalled();
  });
  it('keeps the reply context menu separate from the code selection context menu', () => {
    const onContextMenu = vi.fn();
    render(<DiffViewer {...defaults} onContextMenu={onContextMenu} inlineThreads={[
      { id: 'reply', context, content: <input aria-label="Reply menu" /> },
    ]} />);
    fireEvent.contextMenu(screen.getByRole('textbox', { name: 'Reply menu' }));
    expect(onContextMenu).not.toHaveBeenCalled();
    fireEvent.contextMenu(screen.getByTestId('head'));
    expect(onContextMenu).toHaveBeenCalledOnce();
  });
  it('commits current controlled thread content with the parent without restoring a stale reply value', () => {
    const commits: Array<{ body: string; displayed: string | null | undefined }> = [];
    function ControlledThread() {
      const [body, setBody] = useState('');
      useLayoutEffect(() => {
        commits.push({ body, displayed: document.querySelector('[data-reply-preview]')?.textContent });
      }, [body]);
      return <DiffViewer {...defaults} inlineThreads={[{ id: 'controlled', context, content: <>
        <input aria-label="Controlled reply" value={body} onChange={event => setBody(event.target.value)} />
        <span data-reply-preview>{body}</span>
      </> }]} />;
    }
    render(<ControlledThread />);
    fireEvent.change(screen.getByRole('textbox', { name: 'Controlled reply' }), { target: { value: 'Reply with spaces' } });
    expect(commits.at(-1)).toEqual({ body: 'Reply with spaces', displayed: 'Reply with spaces' });
  });
  it('renders provider-connected React content below the selected line on each actual side without markers', () => {
    render(<ProviderContext.Provider value="Reply in context"><DiffViewer {...defaults} inlineThreads={[
      { id: 'base', context, content: <Thread /> },
      { id: 'head', context: { ...context, diffSide: 'HEAD', selectedText: 'new' }, content: <p>Head discussion</p> },
    ]} /></ProviderContext.Provider>);
    expect(screen.getByTestId('base')).toContainElement(screen.getByRole('button', { name: 'Reply in context' }));
    expect(screen.getByTestId('head')).toContainElement(screen.getByText('Head discussion'));
    expect([...harness.base.zones.values()][0]?.afterLineNumber).toBe(1);
    expect(harness.base.deltaDecorations.mock.calls.at(-1)?.[1] ?? []).toHaveLength(0);
  });
  it('preserves expanded threads and reply drafts through polling and new thread data', () => {
    const { rerender } = render(<DiffViewer {...defaults} inlineThreads={[{ id: 'base', context, content: <StatefulThread /> }]} />);
    fireEvent.click(screen.getByRole('button', { name: 'Expand' }));
    fireEvent.change(screen.getByRole('textbox', { name: 'Reply' }), { target: { value: 'Draft reply' } });
    rerender(<DiffViewer {...defaults} viewVersion={1} inlineThreads={[{ id: 'base', context: { ...context }, content: <StatefulThread /> }]} />);
    expect(screen.getByRole('textbox', { name: 'Reply' })).toHaveValue('Draft reply');
  });
  it('keeps BASE discussions visible in inline diff by mapping their validated line to the visible editor', () => {
    render(<DiffViewer {...defaults} diffMode="inline" inlineThreads={[{ id: 'base', context, content: 'Original discussion' }]} />);
    expect(screen.getByTestId('head')).toContainElement(screen.getByText('Original discussion'));
    expect(harness.base.zones.size).toBe(0);
    expect([...harness.head.zones.values()][0]?.afterLineNumber).toBe(1);
  });
  it('identifies exact original snippets instead of implying a new-line anchor for inline replacement hunks', () => {
    harness.lineChanges = [{ originalStartLineNumber: 1, originalEndLineNumber: 2, modifiedStartLineNumber: 1, modifiedEndLineNumber: 3 }];
    const second = { ...context, range: { ...context.range, startLineNumber: 2, endLineNumber: 2 } };
    const threads = [
      { id: 'first', context, content: 'First original discussion' },
      { id: 'second', context: second, content: 'Second original discussion' },
    ];
    const { rerender } = render(<DiffViewer {...defaults} diffMode="inline" inlineThreads={threads} />);
    expect(screen.getByRole('figure', { name: 'BASE · 1–1' })).toHaveTextContent('old');
    expect(screen.getByRole('figure', { name: 'BASE · 2–2' })).toHaveTextContent('old');
    expect([...harness.head.zones.values()].map(zone => zone.afterLineNumber)).toEqual([3, 3]);
    rerender(<DiffViewer {...defaults} inlineThreads={threads} />);
    expect([...harness.base.zones.values()].map(zone => zone.afterLineNumber)).toEqual([1, 2]);
    expect(screen.queryByRole('figure')).not.toBeInTheDocument();
  });
  it('refuses stale revision, other repository, and changed snippet anchors', () => {
    render(<DiffViewer {...defaults} inlineThreads={[
      { id: 'revision', context: { ...context, headSha: 'stale' }, content: 'Stale revision' },
      { id: 'repo', context: { ...context, repositoryAlias: 'frontend' }, content: 'Other repo' },
      { id: 'text', context: { ...context, selectedText: 'wrong' }, content: 'Changed snippet' },
    ]} />);
    expect(harness.base.zones.size).toBe(0); expect(screen.queryByText('Stale revision')).not.toBeInTheDocument();
  });
  it('retains saved discussions and drafts when the reviewed code changes', () => {
    const threads: DiffViewerProps['inlineThreads'] = [{ id: 'saved', context, retainOnChange: true,
      content: ({ outdated, originalContext }) => <>{originalContext}<span>{outdated ? 'Outdated' : 'Current'}</span><StatefulThread /></> }];
    const { rerender } = render(<DiffViewer {...defaults} inlineThreads={threads} />);
    expect(screen.getByText('Current')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Expand' }));
    fireEvent.change(screen.getByRole('textbox', { name: 'Reply' }), { target: { value: 'Keep this draft' } });
    act(() => { harness.base.text = 'edited'; harness.base.contentHandlers.forEach(handler => handler()); });
    expect(screen.getByText('Outdated')).toBeInTheDocument();
    expect(screen.getByRole('figure', { name: 'BASE · 1–1' })).toHaveTextContent('old');
    expect(screen.getByRole('textbox', { name: 'Reply' })).toHaveValue('Keep this draft');
    expect([...harness.base.zones.values()][0]?.afterLineNumber).toBe(1);
    rerender(<DiffViewer {...defaults} revisionContext={{ ...context, headSha: 'next' }} inlineThreads={threads} />);
    expect(screen.getByText('Outdated')).toBeInTheDocument();
    expect(screen.getByRole('textbox', { name: 'Reply' })).toHaveValue('Keep this draft');
  });
  it('clamps a removed line without changing the saved snippet or leaking into another file or repository', () => {
    const removed = { ...context, range: { ...context.range, startLineNumber: 20, endLineNumber: 20 } };
    const model = harness.base.getModel();
    const getModel = vi.spyOn(harness.base, 'getModel').mockReturnValue({ ...model, validateRange: () => context.range });
    const threads: DiffViewerProps['inlineThreads'] = [{ id: 'removed', context: removed, retainOnChange: true,
      content: ({ outdated, originalContext }) => <>{originalContext}{outdated ? 'Removed line discussion' : 'Current'}</> }];
    const { rerender } = render(<DiffViewer {...defaults} inlineThreads={threads} />);
    expect(screen.getByText('Removed line discussion')).toBeInTheDocument();
    expect([...harness.base.zones.values()][0]?.afterLineNumber).toBe(1);
    expect(screen.getByRole('figure', { name: 'BASE · 20–20' })).toHaveTextContent('old');
    for (const revisionContext of [{ ...context, filePath: 'src/other.ts' }, { ...context, repositoryAlias: 'other' }]) {
      rerender(<DiffViewer {...defaults} revisionContext={revisionContext} inlineThreads={threads} />);
      expect(screen.queryByText('Removed line discussion')).not.toBeInTheDocument();
    }
    getModel.mockRestore();
  });
  it('shows retained discussions even when the file no longer has a diff', () => {
    harness.base.text = 'same'; harness.head.text = 'same';
    render(<DiffViewer {...defaults} patch="" originalContent="same" modifiedContent="same" inlineThreads={[
      { id: 'saved', context, retainOnChange: true, content: ({ outdated }) => outdated ? 'Saved discussion' : null },
    ]} />);
    expect(screen.getByText('Saved discussion')).toBeInTheDocument();
  });
  it('resizes to expanded content and removes zones and observers when switching to patch', () => {
    const props = { ...defaults, inlineThreads: [{ id: 'base', context, content: <p>Discussion</p> }] };
    const { rerender, unmount } = render(<DiffViewer {...props} />);
    const node = screen.getByText('Discussion').closest('.code-inline-thread-content')!;
    vi.spyOn(node, 'getBoundingClientRect').mockReturnValue({ height: 220 } as DOMRect);
    act(() => harness.observers.at(-1)!.callback([], {} as ResizeObserver));
    expect(harness.base.layouts.at(-1)).toBeGreaterThanOrEqual(220);
    rerender(<DiffViewer {...props} diffMode="patch" />);
    expect(harness.base.zones.size).toBe(0); expect(screen.queryByText('Discussion')).not.toBeInTheDocument();
    expect(harness.observers.every(observer => observer.disconnect.mock.calls.length > 0)).toBe(true);
    unmount(); expect(harness.base.modelHandlers.size).toBe(0);
  });
  it('unmounts portal content when a file switch removes its only available side', () => {
    const disposed = vi.fn();
    function Content() { useEffect(() => disposed, []); return <span>BASE lifecycle</span>; }
    const props = { ...defaults, inlineThreads: [{ id: 'base', context, content: <Content /> }] };
    const { rerender } = render(<DiffViewer {...props} />);
    rerender(<DiffViewer {...props} mode="file" content="new" />);
    expect(disposed).toHaveBeenCalledOnce();
    expect(harness.base.host).toHaveAttribute('aria-hidden', 'true');
  });
  it('revalidates models and clears unmounted file-side content', () => {
    const props = { ...defaults, inlineThreads: [{ id: 'base', context, content: 'Base note' },
      { id: 'head', context: { ...context, diffSide: 'HEAD' as const, selectedText: 'new' }, content: 'Head note' }] };
    const { rerender, unmount } = render(<DiffViewer {...props} />);
    expect(screen.getByText('Base note')).toBeInTheDocument();
    act(() => { harness.base.text = 'changed'; harness.base.contentHandlers.forEach(handler => handler()); });
    expect(screen.queryByText('Base note')).not.toBeInTheDocument();
    rerender(<DiffViewer {...props} mode="file" content="new" />);
    expect(harness.base.zones.size).toBe(0); expect(screen.getByText('Head note')).toBeInTheDocument();
    unmount(); expect(harness.head.zones.size).toBe(0); expect(harness.head.contentHandlers.size).toBe(0);
  });
});
});

describe('DiffViewer.reviewContext.test', () => {
// Дубли @monaco-editor/react из исходного мока: onMount раздаёт editors.base/editors.head.
const ReviewContextEditor = function MockEditor({ onMount }: { onMount: (editor: unknown) => void }) {
  const mount = useRef(onMount);
  useEffect(() => { mount.current(editors.head); }, []);
  return <div data-testid="source-editor" />;
};
const ReviewContextDiffEditor = function MockDiffEditor({ onMount }: { onMount: (editor: unknown) => void }) {
  const mount = useRef(onMount);
  useEffect(() => { mount.current({ getOriginalEditor: () => editors.base, getModifiedEditor: () => editors.head }); }, []);
  return <div data-testid="diff-review" />;
};
beforeEach(() => {
  monacoMock.Editor = ReviewContextEditor as unknown as ComponentType<Record<string, unknown>>;
  monacoMock.DiffEditor = ReviewContextDiffEditor as unknown as ComponentType<Record<string, unknown>>;
});
beforeEach(() => {
  editors.base.text = 'old'; editors.head.text = 'new';
  editors.base.deltaDecorations.mockClear(); editors.head.deltaDecorations.mockClear();
  editors.base.setSelection.mockClear(); editors.head.setSelection.mockClear();
});
function contextClick(side: 'base' | 'head') {
  act(() => { editors[side].context?.({ event: { posx: 8, posy: 9, preventDefault: vi.fn() } }); });
}
const metadata = { repositoryAlias: 'backend', filePath: 'src/a.ts', baseSha: 'a'.repeat(40), headSha: 'b'.repeat(40) };
describe('Monaco exact review context', () => {
  it('captures artifact Source without Git metadata and refuses jumps after gate or checksum changes', () => {
    const artifactContext = { workspace_path: '.hgsdlc/nodes/report/attempt-1/report.md', content_sha256: 'a'.repeat(64) };
    const revisionContext = { contextType: 'RUN_ARTIFACT' as const, artifactContext, sourceKey: 'gate:gate-1' };
    const context = { ...revisionContext, diffSide: 'HEAD' as const, selectedText: 'new', range: selectionContext.range };
    const onContextMenu = vi.fn();
    const { rerender } = render(<DiffViewer mode="file" content="new" revisionContext={revisionContext} onContextMenu={onContextMenu} jumpTo={context} />);
    contextClick('head');
    expect(onContextMenu.mock.calls[0]?.[0].selectionContext).toEqual(context);
    expect(onContextMenu.mock.calls[0]?.[0].selectionContext).not.toHaveProperty('repositoryAlias');
    expect(editors.head.setSelection).toHaveBeenCalledWith(context.range);
    editors.head.setSelection.mockClear();
    rerender(<DiffViewer mode="file" content="new" revisionContext={{ ...revisionContext, sourceKey: 'gate:gate-2' }} jumpTo={{ ...context }} />);
    expect(editors.head.setSelection).not.toHaveBeenCalled();
    rerender(<DiffViewer mode="file" content="new" revisionContext={{ ...revisionContext, artifactContext: { ...artifactContext, content_sha256: 'b'.repeat(64) } }} jumpTo={{ ...context }} />);
    expect(editors.head.setSelection).not.toHaveBeenCalled();
  });

  it('captures BASE and HEAD from the actual originating Monaco model and selection', () => {
    const onContextMenu = vi.fn();
    render(<DiffViewer patch="p" originalContent="old" modifiedContent="new" revisionContext={metadata} onContextMenu={onContextMenu} />);
    contextClick('base'); contextClick('head');
    expect(onContextMenu.mock.calls[0]?.[0].selectionContext).toEqual(selectionContext);
    expect(onContextMenu.mock.calls[1]?.[0].selectionContext).toEqual({ ...selectionContext, diffSide: 'HEAD', selectedText: 'new' });
  });
  it('updates metadata after same-path repository/revision switches and disposes both side listeners', () => {
    const onContextMenu = vi.fn();
    const { rerender, unmount } = render(<DiffViewer patch="p" revisionContext={metadata} onContextMenu={onContextMenu} />);
    rerender(<DiffViewer patch="p" revisionContext={{ ...metadata, repositoryAlias: 'frontend', headSha: 'c'.repeat(40) }} onContextMenu={onContextMenu} />);
    contextClick('base');
    expect(onContextMenu.mock.calls[0]?.[0].selectionContext).toMatchObject({ repositoryAlias: 'frontend', headSha: 'c'.repeat(40) });
    unmount(); expect(editors.base.context).toBeUndefined(); expect(editors.head.context).toBeUndefined();
  });
  it('marks both sides only where saved complete context matches, including the actual model snippet', () => {
    const { rerender } = render(<DiffViewer patch="p" revisionContext={metadata} decorations={[
      { context: selectionContext, message: 'base note' },
      { context: { ...selectionContext, diffSide: 'HEAD', selectedText: 'new' }, message: 'head note' },
      { context: { ...selectionContext, repositoryAlias: 'frontend' }, message: 'other repo' },
    ]} />);
    expect(editors.base.deltaDecorations.mock.calls.at(-1)?.[1]).toHaveLength(1);
    expect(editors.head.deltaDecorations.mock.calls.at(-1)?.[1]).toHaveLength(1);
    editors.head.text = 'changed';
    rerender(<DiffViewer patch="p2" modifiedContent="changed" revisionContext={metadata} decorations={[{ context: { ...selectionContext, diffSide: 'HEAD', selectedText: 'new' } }]} />);
    expect(editors.head.deltaDecorations.mock.calls.at(-1)?.[1]).toHaveLength(0);
  });
  it('revalidates exact model context before jumping and refuses stale same-SHA text', () => {
    const head = { ...selectionContext, diffSide: 'HEAD' as const, selectedText: 'new' };
    const { rerender } = render(<DiffViewer patch="p" revisionContext={metadata} jumpTo={head} />);
    expect(editors.head.setSelection).toHaveBeenCalledWith(head.range);
    editors.head.setSelection.mockClear(); editors.head.text = 'changed';
    rerender(<DiffViewer patch="p" revisionContext={metadata} jumpTo={{ ...head }} />);
    expect(editors.head.setSelection).not.toHaveBeenCalled();
  });
  it('Source has HEAD context and never advertises a BASE jump', () => {
    const onContextMenu = vi.fn();
    render(<DiffViewer mode="file" content="new" revisionContext={metadata} onContextMenu={onContextMenu} jumpTo={selectionContext} />);
    contextClick('head'); expect(onContextMenu.mock.calls[0]?.[0].selectionContext.diffSide).toBe('HEAD');
    expect(editors.head.setSelection).not.toHaveBeenCalled();
    fireEvent.contextMenu(screen.getByTestId('source-editor'));
    expect(onContextMenu).toHaveBeenCalledTimes(1);
  });
});
});

describe('DiffViewer.test', () => {
let fileScrollTop = 0;
let selection = { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 1 };
let fileDisposed = false;
let mounts = 0;
const fileEditorInstance = {
  saveViewState: vi.fn(() => {
    if (fileDisposed) throw new Error('disposed');
    return { scrollTop: fileScrollTop, selection };
  }),
  restoreViewState: vi.fn((state: { scrollTop: number; selection: typeof selection }) => {
    if (fileDisposed) throw new Error('disposed');
    fileScrollTop = state.scrollTop;
    selection = state.selection;
  }),
  getScrollTop: () => fileScrollTop,
  setScrollTop: (value: number) => {
    fileScrollTop = value;
  },
};
let diffScrollTop = 0;
let diffDisposed = false;
const diffEditorInstance = {
  saveViewState: vi.fn(() => {
    if (diffDisposed) throw new Error('disposed diff');
    return { modified: { scrollTop: diffScrollTop } };
  }),
  restoreViewState: vi.fn((state: { modified?: { scrollTop: number } }) => {
    if (diffDisposed) throw new Error('disposed diff');
    if (state.modified) diffScrollTop = state.modified.scrollTop;
  }),
  getScrollTop: () => diffScrollTop,
  setScrollTop: (value: number) => {
    diffScrollTop = value;
  },
  getModifiedEditor: vi.fn(() => ({
    getModel: vi.fn(() => null),
    deltaDecorations: vi.fn(() => []),
  })),
};

// Contract fake повторяет важный для этой регрессии порядок @monaco-editor/react@4.7:
// onMount и controlled value обрабатываются в passive effects; setValue в readonly-режиме
// сбрасывает viewport. Тест ниже проверяет итоговый scrollTop, а не только вызов spy.
const ContractEditor = function MockEditor({
  value,
  onChange,
  onMount,
  options,
}: {
  value?: string;
  onChange?: (v: string) => void;
  onMount?: (editor: typeof fileEditorInstance) => void;
  options?: { readOnly?: boolean };
}) {
  const onMountRef = useRef(onMount);
  const firstValueEffectRef = useRef(true);
  useEffect(() => {
    fileDisposed = false;
    mounts += 1;
    onMountRef.current?.(fileEditorInstance);
    return () => { fileDisposed = true; };
  }, []);
  useEffect(() => {
    if (firstValueEffectRef.current) {
      firstValueEffectRef.current = false;
      return;
    }
    if (options?.readOnly) {
      fileEditorInstance.setScrollTop(0);
      selection = { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 1 };
    }
  }, [options?.readOnly, value]);
  return (
    <textarea
      data-testid="editor"
      data-readonly={String(!!options?.readOnly)}
      value={value ?? ''}
      onChange={(e) => onChange && onChange(e.target.value)}
    />
  );
};
const ContractDiffEditor = function MockDiffEditor({
  original,
  modified,
  options,
  onMount,
  keepCurrentOriginalModel,
  keepCurrentModifiedModel,
}: {
  original?: string;
  modified?: string;
  options?: Record<string, unknown>;
  onMount?: (editor: typeof diffEditorInstance) => void;
  keepCurrentOriginalModel?: boolean;
  keepCurrentModifiedModel?: boolean;
}) {
  const onMountRef = useRef(onMount);
  const firstValueEffectRef = useRef(true);
  useEffect(() => {
    diffDisposed = false;
    onMountRef.current?.(diffEditorInstance);
    return () => { diffDisposed = true; };
  }, []);
  useEffect(() => {
    if (firstValueEffectRef.current) {
      firstValueEffectRef.current = false;
      return;
    }
    diffEditorInstance.setScrollTop(0);
  }, [modified, original]);
  return (
    <div
      data-testid="diff-editor"
      data-options={JSON.stringify(options ?? {})}
      data-keep-original={String(!!keepCurrentOriginalModel)}
      data-keep-modified={String(!!keepCurrentModifiedModel)}
    />
  );
};
beforeEach(() => {
  monacoMock.Editor = ContractEditor as unknown as ComponentType<Record<string, unknown>>;
  monacoMock.DiffEditor = ContractDiffEditor as unknown as ComponentType<Record<string, unknown>>;
});

// В v2 useThemeMode/configureMonacoThemes/getMonacoThemeName приходят из @shared/index.


afterEach(() => {
  vi.restoreAllMocks();
  fileScrollTop = 0;
  mounts = 0;
  diffScrollTop = 0;
  fileEditorInstance.saveViewState.mockClear();
  fileEditorInstance.restoreViewState.mockClear();
  diffEditorInstance.saveViewState.mockClear();
  diffEditorInstance.restoreViewState.mockClear();
});

describe('DiffViewer file mode editing', () => {
  it.each(['binary', 'tooLarge', 'deleted'] as const)('does not restore a disposed editor on %s', (flag) => {
    const { rerender } = render(<DiffViewer mode="file" content="before" viewVersion={0} />);
    expect(() => rerender(<DiffViewer mode="file" content="after" viewVersion={1} {...{ [flag]: true }} />))
      .not.toThrow();
    expect(screen.queryByTestId('editor')).toBeNull();
    expect(fileEditorInstance.restoreViewState).not.toHaveBeenCalled();
  });

  it('keeps the editor instance, cursor, selection and scroll through the complete workbench', async () => {
    const source = {
      loadChanges: vi.fn().mockResolvedValue({ changes: [] }),
      loadFile: vi.fn().mockResolvedValue({ content: 'before', hash: 'H1' }),
      loadDiff: vi.fn().mockResolvedValue({}),
    } as unknown as DataSourceAdapter;
    const { rerender } = render(<CodeChangesWorkbench dataSource={source} refreshKey={0}
      focusPath="main.ts" showFullTree={false} />);
    const node = await screen.findByTestId('editor');
    await waitFor(() => expect(mounts).toBe(1));
    const initialMounts = mounts;
    for (const selected of [
      { startLineNumber: 2, startColumn: 3, endLineNumber: 2, endColumn: 3 },
      { startLineNumber: 2, startColumn: 3, endLineNumber: 4, endColumn: 7 },
    ]) {
      selection = selected;
      fileScrollTop = 420;
      vi.mocked(source.loadFile).mockResolvedValueOnce({ content: JSON.stringify(selected), hash: 'H2' });
      await act(async () => rerender(<CodeChangesWorkbench dataSource={source}
        refreshKey={selected.endLineNumber} focusPath="main.ts" showFullTree={false} />));
      expect(screen.getByTestId('editor')).toBe(node);
      expect(mounts).toBe(initialMounts);
      expect(selection).toEqual(selected);
      expect(fileScrollTop).toBe(420);
    }
  });

  it('shows saved Source when readonly and restores the draft when editing returns', async () => {
    const source = {
      fullTree: false,
      loadChanges: vi.fn().mockResolvedValue({ changes: [] }),
      loadFile: vi.fn().mockResolvedValue({ content: 'before', hash: 'H1' }),
      loadDiff: vi.fn().mockResolvedValue({}),
    } as unknown as DataSourceAdapter;
    const { rerender } = render(
      <CodeChangesWorkbench
        dataSource={source}
        focusPath="main.ts"
        showFullTree={false}
        editMode="direct-save"
        backgroundRefreshEnabled={false}
      />,
    );
    const editor = await screen.findByTestId('editor');
    fireEvent.change(editor, { target: { value: 'unsaved draft' } });

    rerender(
      <CodeChangesWorkbench
        dataSource={source}
        focusPath="main.ts"
        showFullTree={false}
        editMode="readonly"
        backgroundRefreshEnabled={false}
      />,
    );

    expect(screen.getByTestId('editor')).toHaveValue('before');
    expect(screen.getByTestId('editor')).toHaveAttribute('data-readonly', 'true');
    rerender(<CodeChangesWorkbench dataSource={source} focusPath="main.ts" showFullTree={false}
      editMode="direct-save" backgroundRefreshEnabled={false} />);
    expect(screen.getByTestId('editor')).toHaveValue('unsaved draft');
  });

  it('редактируемый когда readOnly=false и зовёт onChange', () => {
    const onChange = vi.fn();
    render(<DiffViewer mode="file" content="hello" readOnly={false} onChange={onChange} />);
    const editor = screen.getByTestId('editor');
    expect(editor.getAttribute('data-readonly')).toBe('false');
    fireEvent.change(editor, { target: { value: 'hello world' } });
    expect(onChange).toHaveBeenCalledWith('hello world');
  });

  it('по умолчанию read-only', () => {
    render(<DiffViewer mode="file" content="hello" />);
    expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('true');
  });

  it('сохраняет фактический scrollTop после passive setValue в readonly Monaco', () => {
    const { rerender } = render(
      <DiffViewer mode="file" viewKey="README.md" viewVersion={1} content="before" />,
    );
    fileEditorInstance.setScrollTop(420);

    rerender(<DiffViewer mode="file" viewKey="README.md" viewVersion={2} content="after" />);

    expect(fileEditorInstance.getScrollTop()).toBe(420);
  });

  it('не восстанавливает view state на controlled-изменении от локального ввода', () => {
    const { rerender } = render(
      <DiffViewer mode="file" viewKey="README.md" viewVersion={1} content="before" readOnly={false} />,
    );

    rerender(<DiffViewer mode="file" viewKey="README.md" viewVersion={1} content="typed" readOnly={false} />);

    expect(fileEditorInstance.saveViewState).not.toHaveBeenCalled();
    expect(fileEditorInstance.restoreViewState).not.toHaveBeenCalled();
  });
});

describe('DiffViewer diff mode whitespace handling', () => {
  it.each(['binary', 'tooLarge', 'deleted', 'empty'] as const)('does not restore a disposed diff on %s', (flag) => {
    const { rerender } = render(<DiffViewer mode="diff" originalContent="a" modifiedContent="b" viewVersion={0} />);
    expect(() => rerender(<DiffViewer mode="diff" originalContent="a"
      modifiedContent={flag === 'empty' ? 'a' : 'b'} viewVersion={1}
      {...(flag === 'empty' ? {} : { [flag]: true })} />)).not.toThrow();
    expect(screen.queryByTestId('diff-editor')).toBeNull();
    expect(diffEditorInstance.restoreViewState).not.toHaveBeenCalled();
  });
  it('БАГ 2: передаёт ignoreTrimWhitespace=false в DiffEditor, чтобы пробельные изменения подсвечивались', () => {
    render(
      <DiffViewer mode="diff" diffMode="side-by-side" originalContent="a" modifiedContent="a " />,
    );
    const diffEditor = screen.getByTestId('diff-editor');
    const options = JSON.parse(diffEditor.getAttribute('data-options') ?? '{}');
    expect(options.ignoreTrimWhitespace).toBe(false);
  });

  it('держит модели за собой (keepCurrentModel), чтобы обойти dispose-order баг @monaco-editor/react при размонтировании DiffEditor', () => {
    render(
      <DiffViewer mode="diff" diffMode="side-by-side" originalContent="a" modifiedContent="b" />,
    );
    const diffEditor = screen.getByTestId('diff-editor');
    expect(diffEditor.getAttribute('data-keep-original')).toBe('true');
    expect(diffEditor.getAttribute('data-keep-modified')).toBe('true');
  });

  it('сохраняет фактический scrollTop после passive setValue в Monaco DiffEditor', () => {
    const { rerender } = render(
      <DiffViewer mode="diff" viewKey="README.md" viewVersion={1} originalContent="a" modifiedContent="b" />,
    );
    diffEditorInstance.setScrollTop(840);

    rerender(
      <DiffViewer mode="diff" viewKey="README.md" viewVersion={2} originalContent="a" modifiedContent="c" />,
    );

    expect(diffEditorInstance.getScrollTop()).toBe(840);
  });
});
});

describe('FileEditorPane.test', () => {
// Дубли из исходных относительных моков: DiffEditor отражает original/modified в data-атрибуты,
// FilePreview/FormArtifactEditor — упрощённые стабы с testid-контрактом (previewKindForPath —
// настоящий из importActual-spread './FilePreview').
const PaneDiffEditor = ({ original, modified }: { original?: string; modified?: string }) => (
  <div
    data-testid="diff-editor"
    data-original={original ?? ''}
    data-modified={modified ?? ''}
  />
);
const PaneFilePreview = ({ path }: { path: string }) => (
  <div data-testid="file-preview">preview:{path}</div>
);
const PaneFormArtifactEditor = ({
  content,
  onChange,
  readOnly,
  renderToolbar,
}: {
  content?: string;
  onChange?: (v: string) => void;
  readOnly?: boolean;
  renderToolbar?: (viewSwitch: ReactNode) => ReactNode;
}) => (
  <div data-testid="form-artifact-editor" data-readonly={String(!!readOnly)}>
    {renderToolbar?.(null)}
    <textarea
      data-testid="form-buffer"
      value={content ?? ''}
      onChange={(e) => onChange && onChange(e.target.value)}
    />
  </div>
);
beforeEach(() => {
  monacoMock.DiffEditor = PaneDiffEditor as unknown as ComponentType<Record<string, unknown>>;
  filePreviewMock.Component = PaneFilePreview as unknown as ComponentType<Record<string, unknown>>;
  formArtifactEditorMock.Component = PaneFormArtifactEditor as unknown as ComponentType<Record<string, unknown>>;
});
const base = {
  selectedPath: 'README.md',
  viewMode: 'file' as const,
  viewData: { content: 'hello', language: 'markdown', hash: 'H1' } as DiffResult & FileData,
  diffMode: 'side-by-side' as const,
  onDiffModeChange: () => {},
  editMode: 'direct-save' as const,
  editedContent: 'hello',
  isDirty: false,
  onEdit: vi.fn(),
  onSave: vi.fn(),
  onRevert: vi.fn(),
  saving: false,
  saveError: '',
  dataSource: {} as DataSourceAdapter,
  hasChanges: true,
};

describe('FileEditorPane', () => {
  it('keeps dirty input text and replies while disabling roots to the saved Source', () => {
    const onComment = vi.fn();
    const props: DiffViewerProps[] = [];
    diffViewerMock.Component = (value) => { props.push(value); return <div>server editor with buffer</div>; };
    render(<FileEditorPane {...base} editMode="buffered" isDirty editedContent="unsaved input" contextMenu={onComment}
      contextMenuLabel="Add review comment" inlineThreads={[{ id: 'old-root', context: { ...selectionContext, diffSide: 'HEAD' }, content: 'reply draft remains' }]} />);
    expect(screen.queryByRole('note')).not.toBeInTheDocument();
    expect(props.at(-1)?.content).toBe('unsaved input');
    act(() => props.at(-1)?.onContextMenu?.({ x: 0, y: 0, selectedText: 'unsaved', range: selectionContext.range, selectionContext }));
    expect(screen.queryByRole('button', { name: 'Add review comment' })).not.toBeInTheDocument();
    expect(props.at(-1)?.inlineThreads?.[0]?.id).toBe('old-root');
    expect(onComment).not.toHaveBeenCalled(); expect(base.onSave).not.toHaveBeenCalled();
  });

  it.each(['src/a.mmd', 'src/a.md'])('opens a discussion in Diff instead of Preview for %s', (filePath) => {
    const props = { ...base, selectedPath: `backend/${filePath}`, viewMode: 'diff' as const,
      viewData: { repository_alias: 'backend', file_path: filePath, base_sha: 'a'.repeat(40), head_sha: 'b'.repeat(40),
        original_content: 'old', modified_content: 'new', patch: 'diff' } };
    const { rerender } = render(<FileEditorPane {...props} />);
    fireEvent.click(screen.getByRole('radio', { name: 'Preview' }));
    rerender(<FileEditorPane {...props} jumpTo={{ ...selectionContext, filePath }} />);
    expect(screen.getByRole('radio', { name: 'Diff' })).toBeChecked();
  });

  it('shows loading instead of the empty-diff message while content is pending', () => {
    render(
      <FileEditorPane
        {...base}
        viewMode="diff"
        viewData={null}
        viewLoading
      />,
    );

    expect(screen.getByText(/loading/i)).toBeInTheDocument();
    expect(screen.queryByText(/no changes in this file/i)).toBeNull();
  });

  it('shows a load error instead of the empty-diff message', () => {
    render(
      <FileEditorPane
        {...base}
        viewMode="diff"
        viewData={null}
        viewError="network down"
      />,
    );

    expect(screen.getByText('network down')).toBeInTheDocument();
    expect(screen.queryByText(/no changes in this file/i)).toBeNull();
  });

  it('keeps the empty-diff message after a successful empty response', () => {
    render(
      <FileEditorPane
        {...base}
        viewMode="diff"
        viewData={{ patch: '', original_content: '', modified_content: '' }}
      />,
    );

    expect(screen.getByText(/no changes in this file/i)).toBeInTheDocument();
  });

  it('Save задизейблен когда нет правок', () => {
    render(<FileEditorPane {...base} />);
    expect(screen.getByRole('button', { name: /save/i })).toBeDisabled();
  });

  it('Save активен и зовёт onSave когда dirty', () => {
    const onSave = vi.fn();
    render(<FileEditorPane {...base} isDirty editedContent="hello EDITED" onSave={onSave} />);
    const btn = screen.getByRole('button', { name: /save/i });
    expect(btn).toBeEnabled();
    fireEvent.click(btn);
    expect(onSave).toHaveBeenCalled();
  });

  it('в buffered-режиме нет кнопки Save (правки уходят на Submit input), Revert доступен', () => {
    render(
      <FileEditorPane {...base} editMode="buffered" isDirty editedContent="hello EDITED" />,
    );
    expect(screen.queryByRole('button', { name: /save/i })).toBeNull();
    expect(screen.getByRole('button', { name: /revert/i })).toBeInTheDocument();
  });

  it('в buffered-режиме при наличии правок показывает подсказку про Submit input', () => {
    render(
      <FileEditorPane {...base} editMode="buffered" isDirty editedContent="hello EDITED" />,
    );
    expect(screen.getByText(/submit input/i)).toBeInTheDocument();
  });

  it('fileEditable=false делает файл read-only даже в buffered-режиме (нет Save/Revert)', () => {
    render(
      <FileEditorPane
        {...base}
        editMode="buffered"
        fileEditable={false}
        isDirty
        editedContent="x"
      />,
    );
    expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('true');
    expect(screen.queryByRole('button', { name: /save/i })).toBeNull();
    expect(screen.queryByRole('button', { name: /revert/i })).toBeNull();
  });

  it('в readonly-режиме нет кнопки Save и редактор read-only', () => {
    render(<FileEditorPane {...base} editMode="readonly" />);
    expect(screen.queryByRole('button', { name: /save/i })).toBeNull();
    expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('true');
  });

  it('показывает таб Preview для preview-форматов и рендерит FilePreview при выборе', () => {
    render(<FileEditorPane {...base} selectedPath="README.md" dataSource={base.dataSource} />);
    const previewTab = screen.getByRole('radio', { name: /preview/i });
    expect(previewTab).toBeInTheDocument();
    fireEvent.click(previewTab);
    expect(screen.getByTestId('file-preview')).toHaveTextContent('preview:README.md');
  });

  it('визуальные форматы (mmd/dbml/svg/jpeg) открываются сразу в Preview, даже при наличии диффа', () => {
    for (const p of ['docs/demo/diagram.mmd', 'docs/demo/schema.dbml', 'docs/demo/logo.svg', 'img/photo.jpeg']) {
      const { unmount } = render(
        <FileEditorPane
          {...base}
          selectedPath={p}
          viewMode="diff"
          hasChanges
          viewData={{ original_content: 'a', modified_content: 'b' }}
        />,
      );
      expect(screen.getByTestId('file-preview')).toHaveTextContent(`preview:${p}`);
      unmount();
    }
  });

  it('editable action-файл открывается сразу в Source (редактируемым), а не в Preview', () => {
    render(
      <FileEditorPane
        {...base}
        editMode="buffered"
        selectedPath="docs/demo/diagram.mmd"
        isActionFile
        viewMode="diff"
        hasChanges
        viewData={{ original_content: 'a', modified_content: 'seq' }}
      />,
    );
    expect(screen.getByTestId('editor')).toBeInTheDocument();
    expect(screen.getByTestId('editor').getAttribute('data-readonly')).toBe('false');
    expect(screen.queryByTestId('file-preview')).toBeNull();
  });

  it('markdown НЕ открывается в Preview по умолчанию (остаётся diff/source)', () => {
    render(
      <FileEditorPane
        {...base}
        selectedPath="README.md"
        viewMode="diff"
        hasChanges
        viewData={{ original_content: 'a', modified_content: 'b' }}
      />,
    );
    expect(screen.queryByTestId('file-preview')).toBeNull();
    expect(screen.getByTestId('diff-editor')).toBeInTheDocument();
  });

  it('не показывает таб Preview для файлов без поддержки preview', () => {
    render(<FileEditorPane {...base} selectedPath="App.java" dataSource={base.dataSource} />);
    expect(screen.queryByRole('radio', { name: /preview/i })).toBeNull();
  });

  it('не показывает таб Diff когда у файла нет изменений', () => {
    render(<FileEditorPane {...base} selectedPath="README.md" dataSource={base.dataSource} hasChanges={false} />);
    expect(screen.queryByRole('radio', { name: /^diff$/i })).toBeNull();
  });

  it('рендерит DiffViewer (не форму) когда forms=false, даже если isForm=true', () => {
    render(<FileEditorPane {...base} forms={false} viewData={{ ...base.viewData, isForm: true }} />);
    expect(screen.queryByTestId('form-artifact-editor')).toBeNull();
    expect(screen.getByTestId('editor')).toBeInTheDocument();
  });

  it('рендерит FormArtifactEditor когда forms=true и viewData.isForm=true', () => {
    render(
      <FileEditorPane
        {...base}
        forms
        viewData={{ ...base.viewData, isForm: true, content: '{"kind":"human-form","fields":[]}' }}
      />,
    );
    expect(screen.getByTestId('form-artifact-editor')).toBeInTheDocument();
    expect(screen.queryByTestId('editor')).toBeNull();
  });

  it('форма прокидывает editedContent/onEdit через тот же dirty-буфер', () => {
    const onEdit = vi.fn();
    render(
      <FileEditorPane
        {...base}
        forms
        viewData={{
          ...base.viewData,
          isForm: true,
          content: '{"kind":"human-form","fields":[]}',
        }}
        editedContent='{"kind":"human-form","fields":[{"id":"q1","value":"x"}]}'
        isDirty
        onEdit={onEdit}
      />,
    );
    const buffer = screen.getByTestId('form-buffer') as HTMLTextAreaElement;
    expect(buffer.value).toBe('{"kind":"human-form","fields":[{"id":"q1","value":"x"}]}');
    fireEvent.change(buffer, { target: { value: '{"kind":"human-form","fields":[]}' } });
    expect(onEdit).toHaveBeenCalledWith('{"kind":"human-form","fields":[]}');
  });

  it('Save-панель над формой ведёт себя как обычно (disabled без dirty)', () => {
    render(<FileEditorPane {...base} forms viewData={{ ...base.viewData, isForm: true }} />);
    expect(screen.getByRole('button', { name: /save/i })).toBeDisabled();
  });

  it('FF1: activeTab следует за viewMode при неизменном selectedPath', () => {
    const diffProps = {
      ...base,
      viewData: { ...base.viewData, original_content: 'old', modified_content: 'new' },
    };
    const { rerender } = render(<FileEditorPane {...diffProps} viewMode="file" />);
    expect(screen.getByTestId('editor')).toBeInTheDocument();
    rerender(<FileEditorPane {...diffProps} viewMode="diff" />);
    expect(screen.queryByTestId('editor')).toBeNull();
    expect(screen.getByTestId('diff-editor')).toBeInTheDocument();
  });

  it('FF1: ручной выбор Preview не сбрасывается на несвязанном ре-рендере с тем же selectedPath/viewMode', () => {
    const { rerender } = render(<FileEditorPane {...base} saveError="" />);
    const previewTab = screen.getByRole('radio', { name: /preview/i });
    fireEvent.click(previewTab);
    expect(screen.getByTestId('file-preview')).toBeInTheDocument();
    // Несвязанный ре-рендер: тот же selectedPath и viewMode, поменялось что-то постороннее (saving).
    rerender(<FileEditorPane {...base} saveError="" saving />);
    expect(screen.getByTestId('file-preview')).toBeInTheDocument();
  });

  it('FF1: viewMode="diff" стабильно — ручной выбор Preview не затирается при изменении canDiff (напр. поллинг changes)', () => {
    const diffProps = {
      ...base,
      selectedPath: 'README.md',
      viewMode: 'diff' as const,
      hasChanges: true,
      viewData: { ...base.viewData, original_content: 'old', modified_content: 'new' },
    };
    const { rerender } = render(<FileEditorPane {...diffProps} />);
    expect(screen.getByTestId('diff-editor')).toBeInTheDocument();

    const previewTab = screen.getByRole('radio', { name: /preview/i });
    fireEvent.click(previewTab);
    expect(screen.getByTestId('file-preview')).toBeInTheDocument();

    rerender(<FileEditorPane {...diffProps} hasChanges={false} />);
    rerender(<FileEditorPane {...diffProps} hasChanges />);
    expect(screen.getByTestId('file-preview')).toBeInTheDocument();
    expect(screen.queryByTestId('diff-editor')).toBeNull();
  });

  it('БАГ 1: Source-таб в readonly-режиме показывает modified_content, когда content отсутствует (файл открыт через openDiff)', () => {
    render(
      <FileEditorPane
        {...base}
        editMode="readonly"
        editedContent=""
        viewData={{
          patch: '',
          original_content: 'a',
          modified_content: 'hello MODIFIED',
          language: 'markdown',
        }}
      />,
    );
    expect(screen.getByTestId('editor')).toHaveValue('hello MODIFIED');
  });

  it('БАГ: Diff-таб показывает отредактированный буфер как modified (diff = base vs правки), а не серверный modified_content', () => {
    render(
      <FileEditorPane
        {...base}
        editMode="buffered"
        selectedPath="src/demo/Sample.java"
        viewMode="diff"
        hasChanges
        isDirty
        editedContent="return a * b + 2;"
        viewData={{
          patch: 'stale',
          original_content: 'return a * b;',
          modified_content: 'return a * b;',
        }}
      />,
    );
    const diff = screen.getByTestId('diff-editor');
    expect(diff.getAttribute('data-modified')).toBe('return a * b + 2;');
    expect(diff.getAttribute('data-original')).toBe('return a * b;');
  });

  it('Diff-таб в readonly показывает серверный modified_content (правок нет)', () => {
    render(
      <FileEditorPane
        {...base}
        editMode="readonly"
        selectedPath="src/demo/Sample.java"
        viewMode="diff"
        hasChanges
        isDirty={false}
        viewData={{ patch: 'p', original_content: 'old', modified_content: 'new' }}
      />,
    );
    const diff = screen.getByTestId('diff-editor');
    expect(diff.getAttribute('data-modified')).toBe('new');
    expect(diff.getAttribute('data-original')).toBe('old');
  });

  it('FF1: при реальном переходе viewMode на "diff" таб всё же следует за ним', () => {
    const diffProps = {
      ...base,
      selectedPath: 'README.md',
      hasChanges: true,
      viewData: { ...base.viewData, original_content: 'old', modified_content: 'new' },
    };
    const { rerender } = render(<FileEditorPane {...diffProps} viewMode="file" />);
    expect(screen.getByTestId('editor')).toBeInTheDocument();

    rerender(<FileEditorPane {...diffProps} viewMode="diff" />);
    expect(screen.getByTestId('diff-editor')).toBeInTheDocument();
    expect(screen.queryByTestId('editor')).toBeNull();
  });
});
});

describe('FilePreview.test', () => {
// Стабы из исходного мока @shared/index (MarkdownPreview/MermaidBlock) и фиксированный
// dbmlToMermaid из исходного мока '../model/dbmlToMermaid'.
const StubMarkdownPreview = ({ markdown }: { markdown: string }) => (
  <div data-testid="markdown-preview">{markdown}</div>
);
const StubMermaidBlock = ({ chart }: { chart: string }) => (
  <div data-testid="mermaid-block">{chart}</div>
);
beforeEach(() => {
  sharedIndex.MarkdownPreview = StubMarkdownPreview;
  sharedIndex.MermaidBlock = StubMermaidBlock;
  vi.mocked(dbmlToMermaid).mockImplementation(() => ({
    chart: 'erDiagram\n  users {\n    int id\n  }',
    warnings: [],
  }));
});
describe('previewKindForPath', () => {
  it('распознаёт поддерживаемые расширения', () => {
    expect(previewKindForPath('README.md')).toBe('markdown');
    expect(previewKindForPath('notes.markdown')).toBe('markdown');
    expect(previewKindForPath('flow.mmd')).toBe('mermaid');
    expect(previewKindForPath('flow.mermaid')).toBe('mermaid');
    expect(previewKindForPath('schema.dbml')).toBe('dbml');
    expect(previewKindForPath('logo.png')).toBe('image');
    expect(previewKindForPath('photo.JPG')).toBe('image');
    expect(previewKindForPath('anim.gif')).toBe('image');
    expect(previewKindForPath('pic.webp')).toBe('image');
    expect(previewKindForPath('icon.svg')).toBe('svg');
  });

  it('возвращает null для неподдерживаемых расширений', () => {
    expect(previewKindForPath('App.java')).toBeNull();
    expect(previewKindForPath('data.json')).toBeNull();
    expect(previewKindForPath(null)).toBeNull();
  });
});

function makeDataSource(overrides: Partial<DataSourceAdapter> = {}): DataSourceAdapter {
  return {
    fullTree: false,
    loadChanges: () => Promise.resolve({}),
    loadDiff: () => Promise.resolve({}),
    loadFile: vi.fn().mockResolvedValue({ content: '# Hello', language: 'markdown', hash: 'H1' }),
    loadRaw: vi.fn().mockResolvedValue(new Blob(['bytes'], { type: 'image/png' })),
    ...overrides,
  } as DataSourceAdapter;
}

describe('FilePreview', () => {
  it.each(['md', 'mmd'])('updates supplied %s content without fetching again', (extension) => {
    const ds = makeDataSource();
    const { rerender } = render(<FilePreview path={`file.${extension}`} dataSource={ds} content="before" />);
    expect(screen.getByText('before')).toBeInTheDocument();
    rerender(<FilePreview path={`file.${extension}`} dataSource={ds} content="after" />);
    expect(screen.getByText('after')).toBeInTheDocument();
    expect(ds.loadFile).not.toHaveBeenCalled();
  });
  beforeEach(() => {
    globalThis.URL.createObjectURL = vi.fn(() => 'blob:mock-url');
    globalThis.URL.revokeObjectURL = vi.fn();
  });

  it('рендерит MarkdownPreview для .md через loadFile', async () => {
    const ds = makeDataSource();
    render(<FilePreview path="README.md" dataSource={ds} />);
    await waitFor(() => expect(screen.getByTestId('markdown-preview')).toBeInTheDocument());
    expect(ds.loadFile).toHaveBeenCalledWith('README.md');
    expect(screen.getByTestId('markdown-preview')).toHaveTextContent('# Hello');
  });

  it('рендерит MermaidBlock для .mmd через loadFile (standalone)', async () => {
    const ds = makeDataSource({
      loadFile: vi.fn().mockResolvedValue({ content: 'graph TD; A-->B;' }) as DataSourceAdapter['loadFile'],
    });
    render(<FilePreview path="flow.mmd" dataSource={ds} />);
    await waitFor(() => expect(screen.getByTestId('mermaid-block')).toBeInTheDocument());
    expect(screen.getByTestId('mermaid-block')).toHaveTextContent('graph TD; A-->B;');
  });

  it('рендерит MermaidBlock из dbmlToMermaid для .dbml', async () => {
    const ds = makeDataSource({
      loadFile: vi.fn().mockResolvedValue({ content: 'Table users { id int }' }) as DataSourceAdapter['loadFile'],
    });
    render(<FilePreview path="schema.dbml" dataSource={ds} />);
    await waitFor(() => expect(screen.getByTestId('mermaid-block')).toBeInTheDocument());
    expect(screen.getByTestId('mermaid-block')).toHaveTextContent('erDiagram');
  });

  it('updates the DBML preview with the latest supplied content and stops parsing when switching to Markdown', async () => {
    vi.mocked(dbmlToMermaid).mockImplementation((content) => ({ chart: content, warnings: [] }));
    const ds = makeDataSource();
    const { rerender } = render(<FilePreview path="schema.dbml" dataSource={ds} content="before" />);
    rerender(<FilePreview path="schema.dbml" dataSource={ds} content="after" />);
    await waitFor(() => expect(screen.getByTestId('mermaid-block')).toHaveTextContent('after'));
    rerender(<FilePreview path="README.md" dataSource={ds} content="markdown" />);
    expect(screen.getByTestId('markdown-preview')).toHaveTextContent('markdown');
    expect(ds.loadFile).not.toHaveBeenCalled();
    expect(screen.queryByTestId('mermaid-block')).not.toBeInTheDocument();
  });

  it('рендерит img с blob src для изображений через loadRaw', async () => {
    const ds = makeDataSource();
    render(<FilePreview path="assets/logo.png" dataSource={ds} />);
    await waitFor(() => expect(screen.getByRole('img')).toBeInTheDocument());
    expect(ds.loadRaw).toHaveBeenCalledWith('assets/logo.png');
    expect(screen.getByRole('img')).toHaveAttribute('src', 'blob:mock-url');
  });

  it('svg тоже рендерится через img+blob (скрипты внутри не исполняются)', async () => {
    const ds = makeDataSource({
      loadRaw: vi
        .fn()
        .mockResolvedValue(new Blob(['<svg></svg>'], { type: 'image/svg+xml' })) as DataSourceAdapter['loadRaw'],
    });
    render(<FilePreview path="diagram.svg" dataSource={ds} />);
    await waitFor(() => expect(screen.getByRole('img', { name: 'diagram.svg' })).toBeInTheDocument());
    expect(ds.loadRaw).toHaveBeenCalledWith('diagram.svg');
  });

  it('невалидный DBML показывает локальную ошибку, не падает', async () => {
    const { dbmlToMermaid } = await import('../model/dbmlToMermaid');
    vi.mocked(dbmlToMermaid).mockImplementationOnce(() => {
      throw new Error('DBML parse error: unexpected token');
    });
    const ds = makeDataSource({
      loadFile: vi.fn().mockResolvedValue({ content: 'garbage' }) as DataSourceAdapter['loadFile'],
    });
    render(<FilePreview path="broken.dbml" dataSource={ds} />);
    await waitFor(() => expect(screen.getByText(/DBML parse error/i)).toBeInTheDocument());
  });

  it('без dataSource показывает предупреждение и не вызывает loadFile/loadRaw', () => {
    // @ts-expect-error intentionally undefined dataSource — воспроизводит старый контракт v1.
    render(<FilePreview path="README.md" dataSource={undefined} />);
    expect(screen.getByText('Preview unavailable')).toBeInTheDocument();
    expect(screen.getByText('No data source available')).toBeInTheDocument();
  });

  it('не падает и показывает локальную ошибку, когда dataSource без loadRaw (регресс краша гейта)', async () => {
    const ds = { loadFile: vi.fn() } as unknown as DataSourceAdapter;
    expect(() => render(<FilePreview path="logo.svg" dataSource={ds} />)).not.toThrow();
    await waitFor(() => expect(screen.getByText('Preview error')).toBeInTheDocument());
    expect(ds.loadFile).not.toHaveBeenCalled();
  });
});
});

describe('FormArtifactEditor.test', () => {
// Дубли из исходных моков: @monaco-editor/react (json-editor с onDidBlurEditorText) и
// @shared/index (isHumanForm-парсер + макет HumanFormViewer с инвариантом readOnly).
const JsonEditorStub = ({
  value,
  onChange,
  onMount,
  options,
}: {
  value?: string;
  onChange?: (v: string) => void;
  onMount?: (editor: { onDidBlurEditorText: (fn: () => void) => void }) => void;
  options?: { readOnly?: boolean };
}) => {
  let blurHandler: () => void = () => {};
  if (onMount) {
    onMount({ onDidBlurEditorText: (fn: () => void) => { blurHandler = fn; } });
  }
  return (
    <textarea
      data-testid="json-editor"
      data-readonly={String(!!options?.readOnly)}
      value={value ?? ''}
      onChange={(e) => onChange && onChange(e.target.value)}
      onBlur={() => blurHandler()}
    />
  );
};
const stubIsHumanForm = (content: string | undefined) => {
  try {
    const parsed = content ? JSON.parse(content) : null;
    return parsed && parsed.kind === 'human-form' ? parsed : null;
  } catch {
    return null;
  }
};
const StubHumanFormViewer = ({
  formJson,
  onChange,
  readOnly,
}: {
  formJson: { title?: string; fields?: Array<{ id: string; label?: string }> };
  onChange?: (next: string) => void;
  readOnly?: boolean;
}) => (
  <div>
    <h2>{formJson.title}</h2>
    {/* В реальном HumanFormViewer в readOnly-режиме поля-инпуты не рендерятся
        (вместо них показываются только значения). Эмулируем этот инвариант в макете,
        чтобы ассерт `queryByLabelText('Comment')` вёл себя как в v1. */}
    {!readOnly &&
      (formJson.fields || []).map((field) => (
        <input
          key={field.id}
          aria-label={field.label}
          disabled={readOnly}
          onChange={(e) => {
            const next = { ...formJson, fields: [{ ...field, value: e.target.value }] };
            onChange?.(JSON.stringify(next));
          }}
        />
      ))}
  </div>
);
beforeEach(() => {
  monacoMock.Editor = JsonEditorStub as unknown as ComponentType<Record<string, unknown>>;
  sharedIndex.isHumanForm = stubIsHumanForm as unknown as typeof sharedIndex.isHumanForm;
  sharedIndex.HumanFormViewer = StubHumanFormViewer as unknown as ComponentType<Record<string, unknown>>;
});
const FORM_JSON = JSON.stringify(
  {
    kind: 'human-form',
    title: 'Approval questionnaire',
    fields: [{ id: 'q1', label: 'Comment', type: 'text', required: false, value: '' }],
  },
  null,
  2,
);

describe('FormArtifactEditor', () => {
  it('по умолчанию рендерит режим Форма', () => {
    render(<FormArtifactEditor content={FORM_JSON} onChange={vi.fn()} />);
    expect(screen.getByText('Approval questionnaire')).toBeInTheDocument();
    expect(screen.queryByTestId('json-editor')).toBeNull();
  });

  it('переключает на JSON и обратно на Форма', () => {
    render(<FormArtifactEditor content={FORM_JSON} onChange={vi.fn()} />);
    fireEvent.click(screen.getByRole('radio', { name: /json/i }));
    expect(screen.getByTestId('json-editor')).toBeInTheDocument();
    expect(screen.queryByText('Approval questionnaire')).toBeNull();
    fireEvent.click(screen.getByRole('radio', { name: /форма|form/i }));
    expect(screen.getByText('Approval questionnaire')).toBeInTheDocument();
  });

  it('правка в форме зовёт onChange со строкой JSON', () => {
    const onChange = vi.fn();
    render(<FormArtifactEditor content={FORM_JSON} onChange={onChange} />);
    // HumanFormViewer's Form.Item label is a visual sibling (no htmlFor/id linkage to the
    // input), so getByLabelText cannot resolve it; the fixture has a single text field.
    const input = screen.getByRole('textbox');
    fireEvent.change(input, { target: { value: 'looks good' } });
    expect(onChange).toHaveBeenCalledTimes(1);
    const nextStr = onChange.mock.calls[0]?.[0] as string;
    expect(typeof nextStr).toBe('string');
    const parsed = JSON.parse(nextStr) as { fields: Array<{ value: string }> };
    expect(parsed.fields[0]?.value).toBe('looks good');
  });

  it('readOnly: тумблер виден, оба режима нередактируемы', () => {
    render(<FormArtifactEditor content={FORM_JSON} onChange={vi.fn()} readOnly />);
    expect(screen.getByRole('radio', { name: /форма|form/i })).toBeInTheDocument();
    expect(screen.queryByLabelText('Comment')).toBeNull();
    fireEvent.click(screen.getByRole('radio', { name: /json/i }));
    expect(screen.getByTestId('json-editor').getAttribute('data-readonly')).toBe('true');
  });

  it('невалидный JSON на blur показывает ошибку и блокирует переключение на Форма', () => {
    render(<FormArtifactEditor content={FORM_JSON} onChange={vi.fn()} />);
    fireEvent.click(screen.getByRole('radio', { name: /json/i }));
    const editor = screen.getByTestId('json-editor');
    fireEvent.change(editor, { target: { value: '{ not valid json' } });
    fireEvent.blur(editor);
    expect(screen.getByText(/invalid json/i)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('radio', { name: /форма|form/i }));
    // Остались в JSON-режиме — переключение заблокировано.
    expect(screen.getByTestId('json-editor')).toBeInTheDocument();
  });

  it('исправление JSON на blur снимает ошибку и разрешает переключение', () => {
    const onChange = vi.fn();
    const { rerender } = render(<FormArtifactEditor content={FORM_JSON} onChange={onChange} />);
    fireEvent.click(screen.getByRole('radio', { name: /json/i }));
    const editor = screen.getByTestId('json-editor');
    fireEvent.change(editor, { target: { value: '{ bad' } });
    rerender(<FormArtifactEditor content="{ bad" onChange={onChange} />);
    fireEvent.blur(editor);
    expect(screen.getByText(/invalid json/i)).toBeInTheDocument();
    fireEvent.change(editor, { target: { value: FORM_JSON } });
    rerender(<FormArtifactEditor content={FORM_JSON} onChange={onChange} />);
    fireEvent.blur(editor);
    expect(screen.queryByText(/invalid json/i)).toBeNull();
    fireEvent.click(screen.getByRole('radio', { name: /форма|form/i }));
    expect(screen.getByText('Approval questionnaire')).toBeInTheDocument();
  });

  it('правка в JSON-режиме зовёт onChange со строкой (даже до blur)', () => {
    const onChange = vi.fn();
    render(<FormArtifactEditor content={FORM_JSON} onChange={onChange} />);
    fireEvent.click(screen.getByRole('radio', { name: /json/i }));
    const editor = screen.getByTestId('json-editor');
    fireEvent.change(editor, { target: { value: FORM_JSON.replace('Comment', 'Comment updated') } });
    expect(onChange).toHaveBeenCalled();
    expect(typeof onChange.mock.calls.at(-1)?.[0]).toBe('string');
  });
});
});

describe('CodeChangesWorkbench.viewToggle.test', () => {
  function makeSource(changes: CodeChange[], repositories?: Array<{ alias: string; changes: CodeChange[] }>): DataSourceAdapter {
    return {
      fullTree: false,
      loadChanges: async () => ({ changes, repositories, files_changed: changes.length, added: 0, removed: 0 }),
      loadTree: async () => ({ nodes: [] }),
      loadDiff: async () => ({ original_content: 'old', modified_content: 'new', patch: 'p' }),
      loadFile: async () => ({ content: 'new' }),
    } as DataSourceAdapter;
  }

  beforeEach(() => {
    window.localStorage.removeItem(CHANGED_FILES_VIEW_STORAGE_KEY);
  });

  describe('changed files tree regressions', () => {
    it('preserves expansion in other repositories when a directory is toggled', async () => {
      const backend: CodeChange = {
        path: 'backend/src/a.ts', repo_alias: 'backend', repo_path: 'src/a.ts', status: 'modified',
      };
      const frontend: CodeChange = {
        path: 'frontend/app/b.ts', repo_alias: 'frontend', repo_path: 'app/b.ts', status: 'modified',
      };
      render(<ChangedFilesTree changes={[backend, frontend]} repositoryGroups={[
        { alias: 'backend', changes: [backend] },
        { alias: 'frontend', changes: [frontend] },
      ]} />);
      const backendSwitcher = screen.getByTitle('src').closest('.ant-tree-treenode')!
        .querySelector('.ant-tree-switcher')!;
      const frontendSwitcher = screen.getByTitle('app').closest('.ant-tree-treenode')!
        .querySelector('.ant-tree-switcher')!;

      fireEvent.click(backendSwitcher);
      await waitFor(() => expect(screen.queryByTitle(backend.path)).not.toBeInTheDocument());
      expect(screen.getByTitle(frontend.path)).toBeInTheDocument();

      fireEvent.click(backendSwitcher);
      await screen.findByTitle(backend.path);
      expect(screen.getByTitle(frontend.path)).toBeInTheDocument();

      fireEvent.click(frontendSwitcher);
      await waitFor(() => expect(screen.queryByTitle(frontend.path)).not.toBeInTheDocument());
      expect(screen.getByTitle(backend.path)).toBeInTheDocument();
    });

    const replacedFile: CodeChange[] = [
      { path: 'src', status: 'deleted' },
      { path: 'src/a.ts', status: 'added' },
    ];

    it('can collapse a directory that replaces a deleted file at the same path', async () => {
      render(<ChangedFilesTree changes={replacedFile} />);
      const directory = screen.getByText('src', { selector: '.code-tree-node-title' });
      const switcher = directory.closest('.ant-tree-treenode')!.querySelector('.ant-tree-switcher')!;
      expect(switcher).not.toHaveClass('ant-tree-switcher-noop');

      fireEvent.click(switcher);
      await waitFor(() => expect(screen.queryByTitle('src/a.ts')).not.toBeInTheDocument());
      expect(screen.getByText('src', { selector: '.mono' })).toBeInTheDocument();

      fireEvent.click(switcher);
      await screen.findByTitle('src/a.ts');
    });

    it('selects only the deleted file when a directory exists at the same path', () => {
      const onSelect = vi.fn();
      render(<ChangedFilesTree changes={replacedFile} selectedPath="src" onSelect={onSelect} />);
      const file = screen.getByText('src', { selector: '.mono' });
      const selected = document.querySelectorAll('.ant-tree-node-selected');
      expect(selected).toHaveLength(1);
      expect(selected[0]).toContainElement(file);

      fireEvent.click(screen.getByTitle('src/a.ts'));
      expect(onSelect).toHaveBeenLastCalledWith('src/a.ts');
      fireEvent.click(file);
      expect(onSelect).toHaveBeenLastCalledWith('src');
    });
  });

  describe('вид «список» с package', () => {
    it('строка: имя файла слева, package справа, подсказка строки = полный путь', () => {
      const change: CodeChange = {
        path: 'backend/src/main/java/ru/hgd/sdlc/App.java',
        repo_alias: 'backend',
        repo_path: 'src/main/java/ru/hgd/sdlc/App.java',
        status: 'modified',
      };
      render(
        <ChangedFilesList
          changes={[change]}
          repositoryGroups={[{ alias: 'backend', changes: [change] }]}
          selectedPath={null}
          onSelect={() => {}}
        />,
      );
      const row = document.querySelector('.code-changed-files button[title="backend/src/main/java/ru/hgd/sdlc/App.java"]');
      expect(row).not.toBeNull();
      expect(within(row as HTMLElement).getByText('App.java')).toBeInTheDocument();
      expect(within(row as HTMLElement).getByText('src/main/java/ru/hgd/sdlc/')).toBeInTheDocument();
    });

    it('файл в корне репозитория: справа нет package', () => {
      render(<ChangedFilesList changes={[{ path: 'README.md', status: 'modified' }]} selectedPath={null} onSelect={() => {}} />);
      const row = document.querySelector('.code-changed-files button[title="README.md"]');
      expect(row).not.toBeNull();
      expect(within(row as HTMLElement).getByText('README.md')).toBeInTheDocument();
      expect(row!.querySelector('.code-changed-file-package')).toBeNull();
    });
  });

  describe('переключатель видов', () => {
    it('дефолт — список: прежние селекторы .code-changed-files / button[title=path] работают', async () => {
      const ds = makeSource([{ path: 'src/main/App.java', status: 'modified' }]);
      render(<CodeChangesWorkbench dataSource={ds} />);
      await screen.findByText('src/main/App.java');
      expect(document.querySelector('.code-changed-files button[title="src/main/App.java"]')).not.toBeNull();
    });

    it('переключение дерево↔список меняет презентацию того же набора файлов', async () => {
      const ds = makeSource([
        { path: 'src/a.ts', status: 'modified' },
        { path: 'docs/b.md', status: 'added' },
      ]);
      render(<CodeChangesWorkbench dataSource={ds} />);
      await screen.findByText('src/a.ts');
      expect(document.querySelector('.code-changed-files button[title="src/a.ts"]')).not.toBeNull();
      fireEvent.click(screen.getByText('Tree'));
      await waitFor(() => expect(document.querySelector('.code-changed-files button[title="src/a.ts"]')).toBeNull());
      // В дереве оба файла видны листьями (подсказка листа = workspace-путь).
      expect(screen.getByTitle('src/a.ts')).toBeInTheDocument();
      expect(screen.getByTitle('docs/b.md')).toBeInTheDocument();
      fireEvent.click(screen.getByText('List'));
      await waitFor(() => expect(document.querySelector('.code-changed-files button[title="src/a.ts"]')).not.toBeNull());
    });

    it('выбор листа в дереве открывает тот же diff, что выбор в списке', async () => {
      const ds = makeSource([{ path: 'src/nested/deep.ts', status: 'modified' }]);
      const loadDiff = vi.spyOn(ds, 'loadDiff');
      render(<CodeChangesWorkbench dataSource={ds} />);
      await screen.findByText('src/nested/deep.ts');
      fireEvent.click(screen.getByText('Tree'));
      fireEvent.click(await screen.findByTitle('src/nested/deep.ts'));
      await waitFor(() => expect(loadDiff).toHaveBeenCalledWith('src/nested/deep.ts'));
    });
  });

  describe('паритет маркировок и фильтра', () => {
    const markedChanges: CodeChange[] = [
      { path: 'src/artifact.md', status: 'modified', produced: true },
      { path: 'src/action.ts', status: 'modified' },
      { path: 'src/plain.ts', status: 'modified' },
    ];
    const dirty = new Set(['src/artifact.md']);
    const action = new Set(['src/action.ts']);

    it('маркировки dirty/action/артефакта одинаковы в обоих видах', () => {
      const { unmount } = render(
        <ChangedFilesList
          changes={markedChanges}
          selectedPath={null}
          onSelect={() => {}}
          dirtyPaths={dirty}
          actionPaths={action}
        />,
      );
      expect(screen.getAllByTestId('dirty-badge')).toHaveLength(1);
      expect(screen.getAllByTestId('action-badge')).toHaveLength(1);
      expect(screen.getByText('artifact')).toBeInTheDocument();
      unmount();
      render(
        <ChangedFilesTree
          changes={markedChanges}
          selectedPath={null}
          onSelect={() => {}}
          dirtyPaths={dirty}
          actionPaths={action}
        />,
      );
      expect(screen.getAllByTestId('dirty-badge')).toHaveLength(1);
      expect(screen.getAllByTestId('action-badge')).toHaveLength(1);
      expect(screen.getByText('artifact')).toBeInTheDocument();
    });

    const context: CodeSelectionContext = {
      repositoryAlias: 'backend', filePath: 'src/a.ts', baseSha: 'a', headSha: 'b', diffSide: 'HEAD', selectedText: 'new',
      range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4 },
    };
    const filterName = /files with comments|gate.review.comments.filesWithComments/i;

    it('фильтр «файлы с комментариями» не сбрасывается при переключении вида', async () => {
      const ds = makeSource([
        { path: 'backend/src/a.ts', status: 'modified' },
        { path: 'frontend/src/b.ts', status: 'modified' },
      ]);
      render(<CodeChangesWorkbench dataSource={ds} showFullTree={false} runScopeTab commentContexts={[context]} />);
      await screen.findByText('backend/src/a.ts');
      const toggle = screen.getByTestId('changed-files-view-toggle');
      const headerRow = toggle.parentElement!;
      expect(within(headerRow).getByRole('radio', { name: 'Changes' })).toBeChecked();
      expect(within(headerRow).getByRole('radio', { name: 'Artifacts' })).toBeInTheDocument();
      expect(within(toggle).queryByText('Tree')).not.toBeInTheDocument();
      expect(within(toggle).queryByText('List')).not.toBeInTheDocument();
      const tree = within(toggle).getByRole('radio', { name: 'Tree' });
      const list = within(toggle).getByRole('radio', { name: 'List' });
      expect(list).toBeChecked();
      fireEvent.click(screen.getByRole('checkbox', { name: filterName }));
      expect(screen.queryByText('frontend/src/b.ts')).not.toBeInTheDocument();
      fireEvent.click(tree);
      await waitFor(() => expect(screen.getByTitle('backend/src/a.ts')).toBeInTheDocument());
      expect(screen.queryByText('frontend/src/b.ts')).not.toBeInTheDocument();
      expect(screen.getByRole('checkbox', { name: filterName })).toBeChecked();
      expect(tree).toBeChecked();
      fireEvent.click(list);
      expect(list).toBeChecked();
      expect(await screen.findByText('backend/src/a.ts')).toBeInTheDocument();
      expect(screen.queryByText('frontend/src/b.ts')).not.toBeInTheDocument();
    });
  });

  describe('дефолт и запоминание вида', () => {
    it('без сохранённого значения — вид «список» и localStorage пуст', async () => {
      const ds = makeSource([{ path: 'a.js', status: 'modified' }]);
      render(<CodeChangesWorkbench dataSource={ds} />);
      await screen.findByText('a.js');
      expect(document.querySelector('.code-changed-files button[title="a.js"]')).not.toBeNull();
      expect(window.localStorage.getItem(CHANGED_FILES_VIEW_STORAGE_KEY)).toBeNull();
    });

    it('после выбора «дерево» значение пишется в localStorage и читается при следующем монтировании', async () => {
      const ds = makeSource([{ path: 'src/deep/file.ts', status: 'modified' }]);
      const { unmount } = render(<CodeChangesWorkbench dataSource={ds} />);
      await screen.findByText('src/deep/file.ts');
      fireEvent.click(screen.getByText('Tree'));
      expect(window.localStorage.getItem(CHANGED_FILES_VIEW_STORAGE_KEY)).toBe('tree');
      unmount();
      render(<CodeChangesWorkbench dataSource={ds} />);
      await screen.findByTitle('src/deep/file.ts');
      // Дерево активно: кнопок списка нет, лист дерева виден.
      expect(document.querySelector('.code-changed-files button[title="src/deep/file.ts"]')).toBeNull();
    });
  });
});
