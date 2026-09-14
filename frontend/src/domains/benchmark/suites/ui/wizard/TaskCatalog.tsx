/**
 * Каталог задач мастера (01-mockup-spec §9.4): фильтры поиск/тег/сложность,
 * выбрать все/снять все, строки-чекбоксы с tstrip кандидатов, hover-связка
 * строки ↔ квадраты hero-бара через data-sq. Без проекта — плашка-подсказка.
 * Контроль «эталон» есть у каждой задачи (reference/ обязателен) — открывает
 * модалку с его файлами.
 */

import { useTranslation } from 'react-i18next';
import { Modal } from 'antd';
import { CAND_COLORS, candGlyph } from '../../model/constants';
import type { TaskDiff, TaskDto } from '../../model/types';
import type { UseWizardResult } from '../../hooks/useWizard';
import { useTaskReference } from '../../hooks/useTaskReference';
import { ALink } from '../ALink';
import { DiffChip } from '../DiffChip';

interface TaskCatalogProps {
  vm: UseWizardResult;
}

const DIFF_OPTIONS: TaskDiff[] = ['easy', 'medium', 'hard'];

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
    variants,
    toggleTask,
    selectAllFiltered,
    clearTasks,
  } = vm;

  const tstripTitle = t('bench.wizard.tstripHint', {
    glyphs: variants.map((_, i) => candGlyph(i)).join(' '),
  });

  // чип живёт в кликабельной строке-чекбоксе — выбор задачи не переключаем
  const showReference = (e: { stopPropagation: () => void }, task: TaskDto): void => {
    e.stopPropagation();
    reference.open(projectId, task);
  };

  return (
    <div className="card" id="wiz-tasks">
      <div className="wiz-tasks-head">
        <b className="wiz-tasks-count">
          {t('bench.wizard.tasksTitle')} ·{' '}
          {projectId ? (
            <>
              <b>{taskIds.length}</b>/{projectTasks.length}
            </>
          ) : (
            '—'
          )}
        </b>
        <span className="qmark" title={t('bench.wizard.tasksHint')}>
          ?
        </span>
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
      {projectId ? (
        <div className="sel-list wiz-tasks-list">
          {tasksLoading && <div className="empty wiz-tasks-loading">{t('bench.wizard.tasksLoading')}</div>}
          {!tasksLoading &&
            filteredTasks.map((task) => {
              const sel = taskIds.includes(task.id);
              return (
                <div
                  key={task.id}
                  className={`task-row${sel ? ' sel' : ''}`}
                  role="checkbox"
                  aria-checked={sel}
                  tabIndex={0}
                  onClick={() => toggleTask(task.id)}
                  onKeyDown={(event) => {
                    if (event.key === 'Enter' || event.key === ' ') {
                      event.preventDefault();
                      toggleTask(task.id);
                    }
                  }}
                  onMouseEnter={() => hoverTask(task.id, true)}
                  onMouseLeave={() => hoverTask(task.id, false)}
                >
                  <span className="tstrip" title={tstripTitle}>
                    {variants.map((_, i) => (
                      <i key={i} style={sel ? { background: CAND_COLORS[i % CAND_COLORS.length] } : undefined} />
                    ))}
                  </span>
                  <span className="tt">
                    <div className="name" style={sel ? { fontWeight: 600 } : undefined}>
                      {task.title}
                    </div>
                    <div className="id">
                      #{task.taskKey} · {task.tags.join(', ')}
                    </div>
                    <DiffChip diff={task.diff} />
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
                  </span>
                </div>
              );
            })}
          {!tasksLoading && filteredTasks.length === 0 && (
            <div className="empty wiz-tasks-empty">{t('bench.wizard.emptyFilter')}</div>
          )}
        </div>
      ) : (
        <div className="empty wiz-tasks-empty">
          <div className="big">{t('bench.wizard.noProjectTitle')}</div>
          <div className="hint">{t('bench.wizard.noProjectHint')}</div>
        </div>
      )}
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
    </div>
  );
}
