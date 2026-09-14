/**
 * Смоук мастера запуска: рендер с дырами, автоселект задач по проекту, гварды
 * дубля пина, инлайн-подтверждение и сабмит POST /suites с редиректом.
 */

import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';
import { message } from '@shared/index';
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

vi.mock('@shared/index', () => ({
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

    expect(screen.getByText('Собранный эксперимент')).toBeInTheDocument();
    expect(screen.getByText('Запуск эксперимента')).toBeInTheDocument();
    await waitFor(() => expect(goButton()).toBeDisabled());
    await waitFor(() => expect(container.querySelectorAll('select.r-sel').length).toBe(4));
    expect(goButton()).toHaveAttribute('title', 'не хватает: названия · подписи · модели кандидатов · проекта');

    // пины «canonical@version» в селектах слотов, судья — дефолт из настройки
    const flowSelect = container.querySelector('select.r-sel') as HTMLSelectElement;
    expect(Array.from(flowSelect.options).map((o) => o.value)).toEqual(['flow-a@1.0', 'flow-b@2.0']);
    const judgeSelect = container.querySelector('.hero-cond select') as HTMLSelectElement;
    expect(judgeSelect.value).toBe('bench-judge@1.0');
    expect(Array.from(judgeSelect.options).map((o) => o.value)).toEqual([
      'bench-judge@1.0',
      'flow-a@1.0',
      'flow-b@2.0',
    ]);
  });

  it('проект автоселектит задачи; дубль пина блокирует запуск янтарём', async () => {
    const { container } = renderWizard();
    await waitFor(() => expect(container.querySelectorAll('select.r-sel').length).toBe(4));

    const labels = container.querySelectorAll('input.r-lab');
    fireEvent.change(labels[0]!, { target: { value: 'Кандидат А' } });
    fireEvent.change(labels[1]!, { target: { value: 'Кандидат Б' } });
    fireEvent.change(screen.getByPlaceholderText('Название эксперимента'), {
      target: { value: 'Мой эксперимент' },
    });
    const projectSelect = container.querySelector('#wiz-project') as HTMLSelectElement;
    fireEvent.change(projectSelect, { target: { value: 'p1' } });
    const modelSelects = container.querySelectorAll('select.r-sel');
    fireEvent.change(modelSelects[1]!, { target: { value: 'claude-sonnet' } });
    fireEvent.change(modelSelects[3]!, { target: { value: 'claude-sonnet' } });

    await waitFor(() => expect(goButton()).toBeEnabled());
    expect(screen.getByText('готово к запуску · ⌘↩')).toBeInTheDocument();
    expect(
      screen.getByText((_, el) => el?.textContent === 'Задачи · 2/2' && el.tagName === 'B'),
    ).toBeInTheDocument();

    const selects = container.querySelectorAll('select.r-sel');
    fireEvent.change(selects[2]!, { target: { value: 'flow-a@1.0' } });
    await waitFor(() => expect(container.querySelectorAll('.rslot.dup')).toHaveLength(2));
    expect(goButton()).toBeDisabled();
    expect(goButton()).toHaveAttribute('title', 'дубль пина flow-a@1.0');

    fireEvent.change(selects[2]!, { target: { value: 'flow-b@2.0' } });
    await waitFor(() => expect(goButton()).toBeEnabled());
  });

  it('контроль «эталон» есть у каждой задачи и открывает модалку с файлами reference/, не переключая выбор', async () => {
    vi.mocked(getTaskReference).mockResolvedValue({
      files: [{ name: 'checklist.md', content: 'чеклист: BOM и заголовки CSV' }],
    });
    const { container } = renderWizard();
    await waitFor(() => expect(container.querySelectorAll('select.r-sel').length).toBe(4));
    fireEvent.change(container.querySelector('#wiz-project') as HTMLSelectElement, {
      target: { value: 'p1' },
    });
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
  });

  it('инлайн-подтверждение 5с сабмитит POST /suites и редиректит на /benchmark/:id', async () => {
    const { container } = renderWizard();
    await waitFor(() => expect(container.querySelectorAll('select.r-sel').length).toBe(4));

    const labels = container.querySelectorAll('input.r-lab');
    fireEvent.change(labels[0]!, { target: { value: 'Кандидат А' } });
    fireEvent.change(labels[1]!, { target: { value: 'Кандидат Б' } });
    fireEvent.change(screen.getByPlaceholderText('Название эксперимента'), {
      target: { value: 'Мой эксперимент' },
    });
    fireEvent.change(container.querySelector('#wiz-project') as HTMLSelectElement, {
      target: { value: 'p1' },
    });
    const modelSelects = container.querySelectorAll('select.r-sel');
    fireEvent.change(modelSelects[1]!, { target: { value: 'claude-sonnet' } });
    fireEvent.change(modelSelects[3]!, { target: { value: 'claude-sonnet' } });
    await waitFor(() => expect(goButton()).toBeEnabled());

    fireEvent.click(goButton());
    expect(container.textContent).toContain(
      'запустить 2 × 2 = 4 запуска? гейты: авто · судья: bench-judge@1.0',
    );

    fireEvent.click(screen.getByRole('button', { name: '▶ Запустить ⌘↩' }));
    await waitFor(() => expect(createSuite).toHaveBeenCalledTimes(1));
    expect(vi.mocked(createSuite)).toHaveBeenCalledWith({
      name: 'Мой эксперимент',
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
  });

  it('провал загрузки флоу виден ошибкой и дырой, пустые пины не считаются дублем', async () => {
    mocks.apiRequest.mockImplementation(async (path: string) => {
      if (path.startsWith('/flows/query')) throw new Error('flows down');
      if (path.startsWith('/settings/coding-agent/models')) {
        return { models: [{ model_id: 'claude-sonnet' }] };
      }
      throw new Error(`unexpected apiRequest: ${path}`);
    });
    const { container } = renderWizard();
    await waitFor(() => expect(container.querySelectorAll('select.r-sel').length).toBe(4));
    await waitFor(() =>
      expect(vi.mocked(message.errorFrom)).toHaveBeenCalledWith(
        expect.any(Error),
        'Не удалось загрузить опубликованные флоу',
      ),
    );

    const labels = container.querySelectorAll('input.r-lab');
    fireEvent.change(labels[0]!, { target: { value: 'Кандидат А' } });
    fireEvent.change(labels[1]!, { target: { value: 'Кандидат Б' } });
    fireEvent.change(screen.getByPlaceholderText('Название эксперимента'), {
      target: { value: 'Мой эксперимент' },
    });
    fireEvent.change(container.querySelector('#wiz-project') as HTMLSelectElement, {
      target: { value: 'p1' },
    });

    await waitFor(() => expect(screen.getByText('флоу кандидатов')).toBeInTheDocument());
    expect(goButton()).toBeDisabled();
    expect(goButton()).toHaveAttribute('title', 'не хватает: флоу кандидатов · модели кандидатов');
    expect(container.querySelectorAll('.rslot.dup')).toHaveLength(0);
    expect(screen.queryByText('готово к запуску · ⌘↩')).not.toBeInTheDocument();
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
    await waitFor(() => expect(container.querySelectorAll('select.r-sel').length).toBe(4));

    const labels = container.querySelectorAll('input.r-lab');
    fireEvent.change(labels[0]!, { target: { value: 'Кандидат А' } });
    fireEvent.change(labels[1]!, { target: { value: 'Кандидат Б' } });
    fireEvent.change(screen.getByPlaceholderText('Название эксперимента'), {
      target: { value: 'Мой эксперимент' },
    });
    fireEvent.change(container.querySelector('#wiz-project') as HTMLSelectElement, {
      target: { value: 'p1' },
    });
    const modelSelects = container.querySelectorAll('select.r-sel');
    fireEvent.change(modelSelects[1]!, { target: { value: 'claude-sonnet' } });
    fireEvent.change(modelSelects[3]!, { target: { value: 'claude-sonnet' } });

    await waitFor(() =>
      expect(
        screen.getByText((_, el) => el?.textContent === 'Задачи · 200/205' && el.tagName === 'B'),
      ).toBeInTheDocument(),
    );
    expect(vi.mocked(message.warning)).toHaveBeenCalledWith(
      'Задач больше лимита эксперимента (200) — выбраны первые 200',
    );
    await waitFor(() => expect(goButton()).toBeEnabled());

    fireEvent.click(goButton());
    fireEvent.click(screen.getByRole('button', { name: '▶ Запустить ⌘↩' }));
    await waitFor(() => expect(createSuite).toHaveBeenCalledTimes(1));
    const taskIds = vi.mocked(createSuite).mock.calls[0]![0]!.taskIds;
    expect(taskIds).toHaveLength(200);
    expect(taskIds[0]).toBe('t0');
    expect(taskIds[199]).toBe('t199');
  });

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
    await waitFor(() => expect(container.querySelectorAll('select.r-sel').length).toBe(4));
    fireEvent.change(container.querySelector('#wiz-project') as HTMLSelectElement, {
      target: { value: 'p1' },
    });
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
      'Задач больше лимита эксперимента (200) — выбраны первые 200',
    );
  });
});
