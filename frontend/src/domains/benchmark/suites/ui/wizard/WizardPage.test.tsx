/**
 * Смоук мастера запуска: рендер с дырами, автоселект задач по проекту, гварды
 * дубля пина, сабмит POST /suites сразу по кнопке и редирект.
 */

import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiRequestError, message } from '@shared/index';
import { createSuite, getTaskReference, listBenchProjects, listProjectTasks } from '../../api/suitesApi';
import type { SuiteDetails, TaskDto } from '../../model/types';
import { WizardPage } from './WizardPage';

const mocks = vi.hoisted(() => ({
  apiRequest: vi.fn((_path: string) => Promise.resolve({})),
}));

vi.mock('react-i18next', async () => {
  const { resolveRu } = await import('./wizardTestI18n');
  return { useTranslation: () => ({ t: resolveRu }) };
});

vi.mock('@shared/index', async () => ({
  ...await vi.importActual<typeof import('@shared/index')>('@shared/index'),
  useAuth: () => ({ user: { username: 'admin' } }),
  message: { errorFrom: vi.fn(), success: vi.fn(), warning: vi.fn() },
  apiRequest: mocks.apiRequest,
}));
vi.mock('@domains/runtime/run-launch', () => ({
  fetchRuntimeSettings: vi.fn(() =>
    Promise.resolve({ coding_agent: 'claude', bench_judge_flow: 'bench-judge@1.0' }),
  ),
}));
vi.mock('../../api/suitesApi', () => ({
  createSuite: vi.fn(),
  getTaskReference: vi.fn(),
  listBenchProjects: vi.fn(),
  listProjectTasks: vi.fn(),
}));

const TASKS: TaskDto[] = [
  { id: 't1', taskKey: 'add-csv-export', title: 'CSV-экспорт отчёта', tags: ['export'], diff: 'medium' },
  { id: 't2', taskKey: 'fix-pagination-overflow', title: 'Пагинация отчётов', tags: ['reports', 'ui'], diff: 'easy' },
];

function renderWizard() {
  return render(
    <MemoryRouter initialEntries={['/benchmark/new']}>
      <Routes>
        <Route path="/benchmark/new" element={<WizardPage />} />
        <Route path="/benchmark/:suiteId" element={<div>SUITE DETAIL</div>} />
      </Routes>
    </MemoryRouter>,
  );
}

const goButton = () => screen.getByRole('button', { name: /Запустить/ });

// AntD Select: открыть дропдаун контрола с id и кликнуть опцию по title
// (дропдауны живут в портале на body; при повторных открытиях берём последний)
const pickOption = (root: HTMLElement, selectId: string, optionTitle: string): void => {
  const select = root.querySelector(`#${selectId}`)?.closest('.ant-select');
  fireEvent.mouseDown(select!.querySelector('.ant-select-selector')!);
  fireEvent.click(screen.getAllByTitle(optionTitle).at(-1)!);
};

// выпадашки слотов кандидатов (сценарий/модель): порядок [флоу0, модель0, флоу1, модель1];
// закрытые дропдауны AntD в jsdom не вычищаются из DOM — читаем только открытый,
// иначе при переоткрытии раннего селекта последним в DOM висит чужой
const variantSelects = (root: HTMLElement): NodeListOf<Element> => root.querySelectorAll('.r2 .ant-select');
const lastDropdownOptions = (): string[] => {
  const dropdowns = Array.from(
    document.querySelectorAll('.ant-select-dropdown:not(.ant-select-dropdown-hidden)'),
  );
  return Array.from(dropdowns.at(-1)?.querySelectorAll('.ant-select-item-option') ?? []).map((o) => o.textContent);
};
const openVariantSelect = (root: HTMLElement, idx: number): void => {
  const select = variantSelects(root)[idx]!;
  fireEvent.mouseDown(select.querySelector('.ant-select-selector')!);
};
const pickVariantOption = async (optionTitle: string): Promise<void> => {
  await waitFor(() => expect(lastDropdownOptions()).toContain(optionTitle));
  fireEvent.click(screen.getAllByTitle(optionTitle).at(-1)!);
};

describe('WizardPage', () => {
  beforeAll(() => {
    Element.prototype.scrollIntoView = vi.fn();
    // хедер-тулбар живёт в портале — контейнер монтирует AppShell, в jsdom его нет
    const root = document.createElement('div');
    root.id = 'hg-header-actions-root';
    document.body.appendChild(root);
  });

  beforeEach(() => {
    vi.clearAllMocks();
    mocks.apiRequest.mockImplementation(async (path: string) => {
      if (path.startsWith('/flows/query')) {
        return {
          items: [
            { flow_id: 'f1', canonical_name: 'flow-a', version: '1.0', status: 'published', lifecycle_status: 'active' },
            { flow_id: 'f2', canonical_name: 'flow-b', version: '2.0', status: 'published', lifecycle_status: 'active' },
          ],
          has_more: false,
        };
      }
      if (path.startsWith('/settings/coding-agent/models')) {
        return { models: [{ model_id: 'claude-sonnet' }, { model_id: 'claude-haiku' }] };
      }
      throw new Error(`unexpected apiRequest: ${path}`);
    });
    vi.mocked(listBenchProjects).mockResolvedValue([{ id: 'p1', name: 'Kopeyka', tasksCount: 2 }]);
    vi.mocked(listProjectTasks).mockResolvedValue(TASKS);
    vi.mocked(createSuite).mockResolvedValue({ id: 's1' } as SuiteDetails);
  });

  it('показывает дыры черновика, пины опубликованных флоу и дефолт судьи из bench.judge.flow', async () => {
    const { container } = renderWizard();

    expect(screen.getByText('Параметры бенчмарка')).toBeInTheDocument();
    await waitFor(() => expect(goButton()).toBeDisabled());
    await waitFor(() => expect(variantSelects(container).length).toBe(4));
    expect(goButton()).toHaveAttribute('title', 'не хватает: названия · подписи · модели кандидатов · проекта');

    // пины «canonical@version» в селектах слотов, судья — дефолт из настройки
    openVariantSelect(container, 0);
    await waitFor(() => expect(lastDropdownOptions()).toEqual(['flow-a@1.0', 'flow-b@2.0']));
    await pickVariantOption('flow-a@1.0'); // дефолт слота — закрывает дропдаун
    const judgeSelect = container.querySelector('#wiz-judge')?.closest('.ant-select');
    expect(judgeSelect?.textContent).toContain('bench-judge@1.0');
    fireEvent.mouseDown(judgeSelect!.querySelector('.ant-select-selector')!);
    expect(lastDropdownOptions()).toEqual(['bench-judge@1.0', 'flow-a@1.0', 'flow-b@2.0']);
  });

  it('проект автоселектит задачи; дубль комбинации флоу+модель блокирует запуск янтарём', async () => {
    const { container } = renderWizard();
    await waitFor(() => expect(variantSelects(container).length).toBe(4));

    const labels = container.querySelectorAll('input.r-lab');
    fireEvent.change(labels[0]!, { target: { value: 'Кандидат А' } });
    fireEvent.change(labels[1]!, { target: { value: 'Кандидат Б' } });
    fireEvent.change(screen.getByPlaceholderText('Название бенчмарка'), {
      target: { value: 'Мой бенчмарк' },
    });
    pickOption(container, 'wiz-project', 'Kopeyka');
    openVariantSelect(container, 1);
    await pickVariantOption('claude-sonnet');
    openVariantSelect(container, 3);
    await pickVariantOption('claude-sonnet');

    await waitFor(() => expect(goButton()).toBeEnabled());
    expect(
      screen.getByText((_, el) => el?.textContent === 'Задачи · 2/2' && el.tagName === 'B'),
    ).toBeInTheDocument();

    openVariantSelect(container, 2);
    await pickVariantOption('flow-a@1.0');
    await waitFor(() => expect(container.querySelectorAll('.rslot.dup')).toHaveLength(2));
    expect(goButton()).toBeDisabled();
    expect(goButton()).toHaveAttribute('title', 'дубль флоу+модель flow-a@1.0 · claude-sonnet');

    // та же флоу, но другая модель — комбинация уникальна, дубля нет
    openVariantSelect(container, 3);
    await pickVariantOption('claude-haiku');
    await waitFor(() => expect(container.querySelectorAll('.rslot.dup')).toHaveLength(0));
    expect(goButton()).toBeEnabled();

    openVariantSelect(container, 3);
    await pickVariantOption('claude-sonnet');
    await waitFor(() => expect(container.querySelectorAll('.rslot.dup')).toHaveLength(2));

    openVariantSelect(container, 2);
    await pickVariantOption('flow-b@2.0');
    await waitFor(() => expect(goButton()).toBeEnabled());
  }, 25000);

  it('контроль «эталон» есть у каждой задачи и открывает модалку с файлами reference/, не переключая выбор', async () => {
    vi.mocked(getTaskReference).mockResolvedValue({
      files: [{ name: 'checklist.md', content: 'чеклист: BOM и заголовки CSV' }],
    });
    const { container } = renderWizard();
    await waitFor(() => expect(variantSelects(container).length).toBe(4));
    pickOption(container, 'wiz-project', 'Kopeyka');
    const counter = () =>
      screen.getByText((_, el) => el?.textContent === 'Задачи · 2/2' && el.tagName === 'B');
    await waitFor(() => expect(counter()).toBeInTheDocument());

    // эталон обязателен: контроль есть у обеих задач; клик не срывает выбор строки-чекбокса
    const chips = screen.getAllByRole('button', { name: 'эталон' });
    expect(chips.length).toBe(2);
    fireEvent.click(chips[0]!);
    expect(vi.mocked(getTaskReference)).toHaveBeenCalledWith('p1', 't1');
    expect(await screen.findByText('Эталон · CSV-экспорт отчёта')).toBeInTheDocument();
    expect(screen.getByText('checklist.md')).toBeInTheDocument();
    expect(screen.getByText('чеклист: BOM и заголовки CSV')).toBeInTheDocument();
    expect(counter()).toBeInTheDocument();
  }, 15000);

  it('кнопка «Запустить» сразу сабмитит POST /suites и редиректит на /benchmark/:id', async () => {
    const { container } = renderWizard();
    await waitFor(() => expect(variantSelects(container).length).toBe(4));

    const labels = container.querySelectorAll('input.r-lab');
    fireEvent.change(labels[0]!, { target: { value: 'Кандидат А' } });
    fireEvent.change(labels[1]!, { target: { value: 'Кандидат Б' } });
    fireEvent.change(screen.getByPlaceholderText('Название бенчмарка'), {
      target: { value: 'Мой бенчмарк' },
    });
    pickOption(container, 'wiz-project', 'Kopeyka');
    openVariantSelect(container, 1);
    await pickVariantOption('claude-sonnet');
    openVariantSelect(container, 3);
    await pickVariantOption('claude-sonnet');
    await waitFor(() => expect(goButton()).toBeEnabled());

    fireEvent.click(goButton());
    await waitFor(() => expect(createSuite).toHaveBeenCalledTimes(1));
    expect(vi.mocked(createSuite)).toHaveBeenCalledWith({
      name: 'Мой бенчмарк',
      projectId: 'p1',
      gates: 'auto_approve',
      judgeFlow: 'bench-judge@1.0',
      variants: [
        // canonical_name каталога — с версией: BE resolveFlow ищет точное имя
        { label: 'Кандидат А', flowCanonicalName: 'flow-a@1.0', flowVersion: '1.0', model: 'claude-sonnet' },
        { label: 'Кандидат Б', flowCanonicalName: 'flow-b@2.0', flowVersion: '2.0', model: 'claude-sonnet' },
      ],
      taskIds: ['t1', 't2'],
    });
    expect(await screen.findByText('SUITE DETAIL')).toBeInTheDocument();
  }, 15000);

  it('провал POST /suites оставляет сводку ошибок и не редиректит', async () => {
    vi.mocked(createSuite).mockRejectedValueOnce(new ApiRequestError(
      'bad_request: Benchmark name must be unique',
      'bad_request',
      ['Benchmark name must be unique'],
      400,
    ));
    const { container } = renderWizard();
    await waitFor(() => expect(variantSelects(container).length).toBe(4));

    const labels = container.querySelectorAll('input.r-lab');
    fireEvent.change(labels[0]!, { target: { value: 'Кандидат А' } });
    fireEvent.change(labels[1]!, { target: { value: 'Кандидат Б' } });
    fireEvent.change(screen.getByPlaceholderText('Название бенчмарка'), {
      target: { value: 'Мой бенчмарк' },
    });
    pickOption(container, 'wiz-project', 'Kopeyka');
    openVariantSelect(container, 1);
    await pickVariantOption('claude-sonnet');
    openVariantSelect(container, 3);
    await pickVariantOption('claude-sonnet');
    await waitFor(() => expect(goButton()).toBeEnabled());

    fireEvent.click(goButton());
    const alert = await screen.findByRole('alert');
    expect(alert).toHaveTextContent('Benchmark name must be unique');
    // ложного успеха нет: черновик цел, редиректа нет
    expect(screen.getByPlaceholderText('Название бенчмарка')).toHaveValue('Мой бенчмарк');
    expect(screen.queryByText('SUITE DETAIL')).not.toBeInTheDocument();
  }, 15000);

  it('провал загрузки флоу виден ошибкой и дырой, пустые пины не считаются дублем', async () => {
    mocks.apiRequest.mockImplementation(async (path: string) => {
      if (path.startsWith('/flows/query')) throw new Error('flows down');
      if (path.startsWith('/settings/coding-agent/models')) {
        return { models: [{ model_id: 'claude-sonnet' }] };
      }
      throw new Error(`unexpected apiRequest: ${path}`);
    });
    const { container } = renderWizard();
    await waitFor(() => expect(variantSelects(container).length).toBe(4));
    await waitFor(() =>
      expect(vi.mocked(message.errorFrom)).toHaveBeenCalledWith(
        expect.any(Error),
        'Не удалось загрузить опубликованные флоу',
      ),
    );

    const labels = container.querySelectorAll('input.r-lab');
    fireEvent.change(labels[0]!, { target: { value: 'Кандидат А' } });
    fireEvent.change(labels[1]!, { target: { value: 'Кандидат Б' } });
    fireEvent.change(screen.getByPlaceholderText('Название бенчмарка'), {
      target: { value: 'Мой бенчмарк' },
    });
    pickOption(container, 'wiz-project', 'Kopeyka');

    await waitFor(() => expect(screen.getByText('флоу кандидатов')).toBeInTheDocument());
    expect(goButton()).toBeDisabled();
    expect(goButton()).toHaveAttribute('title', 'не хватает: флоу кандидатов · модели кандидатов');
    expect(container.querySelectorAll('.rslot.dup')).toHaveLength(0);
  });

  it('авто-выбор задач проекта капится 200 (MAX_TASKS бэкенда) с предупреждением', async () => {
    const many: TaskDto[] = Array.from({ length: 205 }, (_, i) => ({
      id: `t${i}`,
      taskKey: `task-${i}`,
      title: `Задача ${i}`,
      tags: [],
      diff: 'easy',
    }));
    vi.mocked(listProjectTasks).mockResolvedValue(many);
    const { container } = renderWizard();
    await waitFor(() => expect(variantSelects(container).length).toBe(4));

    const labels = container.querySelectorAll('input.r-lab');
    fireEvent.change(labels[0]!, { target: { value: 'Кандидат А' } });
    fireEvent.change(labels[1]!, { target: { value: 'Кандидат Б' } });
    fireEvent.change(screen.getByPlaceholderText('Название бенчмарка'), {
      target: { value: 'Мой бенчмарк' },
    });
    pickOption(container, 'wiz-project', 'Kopeyka');
    openVariantSelect(container, 1);
    await pickVariantOption('claude-sonnet');
    openVariantSelect(container, 3);
    await pickVariantOption('claude-sonnet');

    await waitFor(() =>
      expect(
        screen.getByText((_, el) => el?.textContent === 'Задачи · 200/205' && el.tagName === 'B'),
      ).toBeInTheDocument(),
    );
    expect(vi.mocked(message.warning)).toHaveBeenCalledWith(
      'Задач больше лимита бенчмарка (200) — выбраны первые 200',
    );
    await waitFor(() => expect(goButton()).toBeEnabled());

    fireEvent.click(goButton());
    await waitFor(() => expect(createSuite).toHaveBeenCalledTimes(1));
    const taskIds = vi.mocked(createSuite).mock.calls[0]![0]!.taskIds;
    expect(taskIds).toHaveLength(200);
    expect(taskIds[0]).toBe('t0');
    expect(taskIds[199]).toBe('t199');
    // 205 строк AntD-таблицы в jsdom медленнее дефолтного таймаута
  }, 15000);

  it('«выбрать все» не превышает лимит 200 задач', async () => {
    const many: TaskDto[] = Array.from({ length: 205 }, (_, i) => ({
      id: `t${i}`,
      taskKey: `task-${i}`,
      title: `Задача ${i}`,
      tags: [],
      diff: 'easy',
    }));
    vi.mocked(listProjectTasks).mockResolvedValue(many);
    const { container } = renderWizard();
    await waitFor(() => expect(variantSelects(container).length).toBe(4));
    pickOption(container, 'wiz-project', 'Kopeyka');
    await waitFor(() =>
      expect(
        screen.getByText((_, el) => el?.textContent === 'Задачи · 200/205' && el.tagName === 'B'),
      ).toBeInTheDocument(),
    );

    fireEvent.click(screen.getByText('снять все'));
    await waitFor(() =>
      expect(
        screen.getByText((_, el) => el?.textContent === 'Задачи · 0/205' && el.tagName === 'B'),
      ).toBeInTheDocument(),
    );

    fireEvent.click(screen.getByText('выбрать все (205)'));
    await waitFor(() =>
      expect(
        screen.getByText((_, el) => el?.textContent === 'Задачи · 200/205' && el.tagName === 'B'),
      ).toBeInTheDocument(),
    );
    expect(vi.mocked(message.warning)).toHaveBeenCalledWith(
      'Задач больше лимита бенчмарка (200) — выбраны первые 200',
    );
  });
});
