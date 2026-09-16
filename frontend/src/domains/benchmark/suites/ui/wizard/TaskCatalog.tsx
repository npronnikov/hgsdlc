/**
 * Каталог задач мастера (01-mockup-spec §9.4): фильтры поиск/тег/сложность,
 * выбрать все/снять все, таблица задач в формате списка ранов (AntD Table):
 * чекбоксы выбора, ячейка-заголовок в две линии, сложность, контроль «эталон»
 * (reference/ обязателен) — модалка с его файлами.
 * hover-связка строки ↔ квадраты hero-бара через data-sq. Без проекта — Empty.
 */

import type { ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { Card, Empty, Modal, Table } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import type { TaskDiff, TaskDto } from '../../model/types';
import type { UseWizardResult } from '../../hooks/useWizard';
import { useTaskReference } from '../../hooks/useTaskReference';
import { ALink } from '../ALink';
import { DiffChip } from '../DiffChip';

interface TaskCatalogProps {
  vm: UseWizardResult;
}

const DIFF_OPTIONS: TaskDiff[] = ['easy', 'medium', 'hard'];
const PAGE_SIZE_OPTIONS = [20, 50, 100, 200];

/** Подсветка квадратов hero-бара при наведении на строку каталога (макет wizHover). */
function hoverTask(id: string, on: boolean): void {
  document.querySelectorAll(`[data-sq="${CSS.escape(id)}"]`).forEach((el) => {
    el.classList.toggle('hl', on);
  });
}

export function TaskCatalog({ vm }: TaskCatalogProps) {
  const { t } = useTranslation();
  const reference = useTaskReference();
  const {
    projectId,
    projectTasks,
    tasksLoading,
    filter,
    setFilter,
    filteredTasks,
    tagOptions,
    taskIds,
    toggleTask,
    selectAllFiltered,
    clearTasks,
  } = vm;

  // чип живёт в кликабельной строке — выбор задачи не переключаем
  const showReference = (e: { stopPropagation: () => void }, task: TaskDto): void => {
    e.stopPropagation();
    reference.open(projectId, task);
  };

  const columns: ColumnsType<TaskDto> = [
    {
      title: t('bench.wizard.colTask'),
      dataIndex: 'title',
      key: 'title',
      render: (_, task): ReactNode => {
        const sel = taskIds.includes(task.id);
        return (
          <div className="wiz-task-cell">
            <div className="wiz-task-main">
              <div className="name" style={sel ? { fontWeight: 600 } : undefined}>
                {task.title}
              </div>
              <div className="id">
                #{task.taskKey} · {task.tags.join(', ')}
              </div>
            </div>
          </div>
        );
      },
    },
    {
      title: t('bench.wizard.colDiff'),
      key: 'diff',
      width: 120,
      render: (_, task): ReactNode => <DiffChip diff={task.diff} />,
    },
    {
      title: t('bench.wizard.colReference'),
      key: 'reference',
      width: 120,
      render: (_, task): ReactNode => (
        <span
          className="diff-chip ref-chip"
          role="button"
          tabIndex={0}
          title={t('bench.wizard.referenceChipHint')}
          onClick={(e) => showReference(e, task)}
          onKeyDown={(e) => {
            if (e.key === 'Enter' || e.key === ' ') {
              e.preventDefault();
              showReference(e, task);
            }
          }}
        >
          <i />
          {t('bench.wizard.referenceChip')}
        </span>
      ),
    },
  ];

  return (
    <Card className="wiz-card" id="wiz-tasks">
      <div className="wiz-tasks-head">
        {projectId && (
          <b className="wiz-tasks-count">
            {t('bench.wizard.tasksTitle')} ·{' '}
            <b>{taskIds.length}</b>/{projectTasks.length}
          </b>
        )}
        {projectId && (
          <>
            <span className="spacer" />
            <input
              className="ipt wiz-tasks-search"
              placeholder={t('bench.wizard.searchPlaceholder')}
              value={filter.q}
              onChange={(e) => setFilter((f) => ({ ...f, q: e.target.value }))}
            />
            <select
              className="ipt"
              value={filter.tag}
              onChange={(e) => setFilter((f) => ({ ...f, tag: e.target.value }))}
            >
              <option value="">{t('bench.wizard.allTags')}</option>
              {tagOptions.map((tag) => (
                <option key={tag} value={tag}>
                  {tag}
                </option>
              ))}
            </select>
            <select
              className="ipt"
              value={filter.diff}
              onChange={(e) => setFilter((f) => ({ ...f, diff: e.target.value }))}
            >
              <option value="">{t('bench.wizard.anyDiff')}</option>
              {DIFF_OPTIONS.map((d) => (
                <option key={d} value={d}>
                  {t(`bench.diff.${d}`)}
                </option>
              ))}
            </select>
            <ALink onClick={selectAllFiltered}>{t('bench.wizard.selectAll', { count: filteredTasks.length })}</ALink>
            <ALink onClick={clearTasks}>{t('bench.wizard.clearAll')}</ALink>
          </>
        )}
      </div>
      <Table<TaskDto>
        rowKey="id"
        loading={tasksLoading}
        columns={columns}
        dataSource={projectId ? filteredTasks : []}
        tableLayout="fixed"
        pagination={{ pageSize: 20, showSizeChanger: true, pageSizeOptions: PAGE_SIZE_OPTIONS, hideOnSinglePage: true }}
        locale={{
          emptyText: projectId ? (
            <Empty description={t('bench.wizard.emptyFilter')} />
          ) : (
            <Empty
              className="wiz-tasks-empty"
              description={
                <>
                  <div className="big">{t('bench.wizard.noProjectTitle')}</div>
                  <div className="hint">{t('bench.wizard.noProjectHint')}</div>
                </>
              }
            />
          ),
        }}
        rowSelection={{
          selectedRowKeys: taskIds,
          onSelect: (task, selected) => {
            if (selected !== taskIds.includes(task.id)) toggleTask(task.id);
          },
          // масс-выбор — только через линк «выбрать все»: он держит лимит 200 с предупреждением
          onSelectAll: (selected) => (selected ? selectAllFiltered() : clearTasks()),
        }}
        onRow={(task) => ({
          onClick: (e) => {
            if ((e.target as HTMLElement).closest('.ant-table-selection-column')) return;
            toggleTask(task.id);
          },
          onMouseEnter: () => hoverTask(task.id, true),
          onMouseLeave: () => hoverTask(task.id, false),
          style: { cursor: 'pointer' },
        })}
      />
      <Modal
        open={reference.task != null}
        title={t('bench.wizard.referenceTitle', { task: reference.task?.title ?? '' })}
        footer={null}
        width={720}
        onCancel={reference.close}
      >
        <div className="ref-note">{t('bench.wizard.referenceNote')}</div>
        {reference.loading && <div className="ref-loading">{t('bench.wizard.referenceLoading')}</div>}
        {reference.files.map((file) => (
          <div className="ref-file" key={file.name}>
            <div className="ref-name">{file.name}</div>
            <pre>{file.content}</pre>
          </div>
        ))}
      </Modal>
    </Card>
  );
}
