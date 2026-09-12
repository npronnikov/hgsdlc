/**
 * Стейт мастера запуска эксперимента (01-mockup-spec §9): слоты кандидатов K 2..5,
 * гейты/судья/проект, каталог задач с фильтрами, holes/dup-пины, инлайн-подтверждение 5с.
 * Селекты мастера — существующие каталог-эндпоинты (03-platform-integration §5/§12:
 * /flows/query?status=published, /settings/runtime, /settings/coding-agent/models);
 * бенчмарк-REST — через suitesApi.
 */

import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { apiRequest, message } from '@shared/index';
import { fetchRuntimeSettings } from '@domains/runtime/run-launch';
import { createSuite, listBenchProjects, listProjectTasks } from '../api/suitesApi';
import { MERGE_THRESHOLD } from '../model/constants';
import type {
  BenchProject,
  GatesMode,
  SuiteCreatePayload,
  TaskDto,
  VariantCreateInput,
} from '../model/types';

export interface WizardVariant {
  label: string;
  /** Пин опубликованного флоу «canonical@version». */
  flow: string;
  /** null → дефолт каталога (в POST не уходит). */
  model: string | null;
}

export type WizardHoleId = 'name' | 'label' | 'pins' | 'model' | 'judge' | 'project' | 'tasks';
export interface WizardHole {
  id: WizardHoleId;
  text: string;
}

export interface WizardTaskFilter {
  q: string;
  tag: string;
  diff: string;
}

const MIN_VARIANTS = 2;
/** Флоу-судья обязан быть помечен этим тегом в каталоге. */
const JUDGE_TAG = 'benchmark_judge';
// зеркало BenchSuiteService.MAX_VARIANTS
export const MAX_VARIANTS = 10;
// зеркало BenchSuiteService.MAX_TASKS — сервер жёстко отклоняет больше
const MAX_TASKS = 200;
const CONFIRM_TIMEOUT_MS = 5000;

/** BE resolveFlow для вариантов требует точный canonical_name каталога — с версией. */
function pinToVariantInput(pin: string, label: string, model: string | null): VariantCreateInput {
  const at = pin.lastIndexOf('@');
  return {
    label,
    flowCanonicalName: pin,
    flowVersion: at > 0 ? pin.slice(at + 1) : '',
    model: model ?? undefined,
  };
}

/** Опубликованные флоу (последняя published-версия каждого) — пины «canonical@version». */
async function fetchPublishedFlowPins(opts: { tag?: string } = {}): Promise<string[]> {
  const pins: string[] = [];
  const seen = new Set<string>();
  let cursor: string | null = null;
  for (let page = 0; page < 10; page += 1) {
    const query = new URLSearchParams({ status: 'published', lifecycleStatus: 'active', limit: '100' });
    if (opts.tag) query.set('tag', opts.tag);
    if (cursor) query.set('cursor', cursor);
    const data = await apiRequest<{
      items?: Array<Record<string, unknown>>;
      next_cursor?: string | null;
      has_more?: boolean;
    }>(`/flows/query?${query.toString()}`);
    for (const raw of data?.items ?? []) {
      const canonical = String(raw.canonical_name ?? raw.flow_id ?? '');
      if (!canonical) continue;
      const version = String(raw.version ?? '');
      // canonical_name каталога уже содержит версию — не приклеиваем вторую
      const pin = version && !canonical.endsWith(`@${version}`) ? `${canonical}@${version}` : canonical;
      if (seen.has(pin)) continue;
      seen.add(pin);
      pins.push(pin);
    }
    if (!data?.has_more || !data.next_cursor) break;
    cursor = data.next_cursor;
  }
  return pins;
}

export function useWizard() {
  const { t } = useTranslation();
  const [name, setName] = useState('');
  const [nameTouched, setNameTouched] = useState(false);
  const [variants, setVariants] = useState<WizardVariant[]>([]);
  const [taskIds, setTaskIds] = useState<string[]>([]);
  const [gates, setGates] = useState<GatesMode>('auto_approve');
  const [judgeFlow, setJudgeFlow] = useState('');
  const [projectId, setProjectId] = useState('');
  const [filter, setFilter] = useState<WizardTaskFilter>({ q: '', tag: '', diff: '' });
  const [confirming, setConfirming] = useState(false);
  const [submitting, setSubmitting] = useState(false);
  const [submittedId, setSubmittedId] = useState<string | null>(null);

  const [flowPins, setFlowPins] = useState<string[]>([]);
  const [modelOptions, setModelOptions] = useState<string[]>([]);
  const [projects, setProjects] = useState<BenchProject[]>([]);
  const [projectTasks, setProjectTasks] = useState<TaskDto[]>([]);
  const [tasksLoading, setTasksLoading] = useState(false);
  const [pinsLoaded, setPinsLoaded] = useState(false);
  const [judgeDefault, setJudgeDefault] = useState<string | null>(null);
  const [judgePins, setJudgePins] = useState<string[]>([]);

  const confirmTimer = useRef<number | null>(null);
  const clearConfirmTimer = () => {
    if (confirmTimer.current != null) window.clearTimeout(confirmTimer.current);
    confirmTimer.current = null;
  };
  useEffect(() => clearConfirmTimer, []);

  // Начальная загрузка: опубликованные флоу (пины), настройки (агент + bench.judge.flow),
  // проекты с задачами, модели ACP-каталога агента.
  useEffect(() => {
    let active = true;
    void (async () => {
      const [pinsResult, judgePinsResult, settings, projectList] = await Promise.all([
        fetchPublishedFlowPins().then(
          (pins) => ({ pins }),
          (err: unknown) => ({ err }),
        ),
        // судья — только флоу с тегом benchmark_judge (иначе в списке все флоу каталога)
        fetchPublishedFlowPins({ tag: JUDGE_TAG }).then(
          (pins) => ({ pins }),
          (err: unknown) => ({ err }),
        ),
        fetchRuntimeSettings<Record<string, unknown>>(),
        listBenchProjects().catch((err: unknown) => {
          message.errorFrom(err, t('bench.wizard.loadProjectsFailed'));
          return null;
        }),
      ]);
      if (!active) return;
      if ('err' in pinsResult) {
        message.errorFrom(pinsResult.err, t('bench.wizard.loadFlowsFailed'));
      } else {
        setFlowPins(pinsResult.pins);
      }
      if (!('err' in judgePinsResult)) setJudgePins(judgePinsResult.pins);
      setPinsLoaded(true);
      if (projectList) setProjects(projectList.filter((p) => p.tasksCount > 0));
      const rawJudge = settings?.bench_judge_flow;
      setJudgeDefault(typeof rawJudge === 'string' && rawJudge.trim() ? rawJudge.trim() : null);
      const agent = settings?.coding_agent;
      if (typeof agent === 'string' && agent) {
        try {
          const data = await apiRequest<{ models?: Array<{ model_id: string }> }>(
            `/settings/coding-agent/models?coding_agent=${encodeURIComponent(agent)}`,
          );
          if (active) {
            setModelOptions((data?.models || []).map((m) => m.model_id).filter(Boolean));
          }
        } catch {
          // модели недоступны — селект останется пустым, дефолт каталога всё равно валиден
        }
      }
    })();
    return () => {
      active = false;
    };
    // разовая загрузка справочников; смена языка пересборку не требует
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  // Дефолтные 2 слота кандидатов — как только известны пины флоу.
  useEffect(() => {
    if (!pinsLoaded || variants.length > 0) return;
    const slot = (i: number): WizardVariant => ({
      label: '',
      flow: flowPins[i] ?? flowPins[0] ?? '',
      model: null,
    });
    setVariants([slot(0), slot(1)]);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [pinsLoaded, flowPins]);

  const judgeOptions = useMemo(
    () => (judgeDefault && !judgePins.includes(judgeDefault) ? [judgeDefault, ...judgePins] : judgePins),
    [judgePins, judgeDefault],
  );

  // Дефолт судьи: bench.judge.flow из настроек, иначе первый пункт (BUILD_PLAN §5).
  useEffect(() => {
    if (judgeFlow || !pinsLoaded) return;
    const fallback = judgeDefault ?? judgeOptions[0];
    if (fallback) setJudgeFlow(fallback);
  }, [judgeFlow, judgeDefault, judgeOptions, pinsLoaded]);

  // ───────── производные ─────────

  const K = variants.length;
  const M = taskIds.length;
  const runs = M * K;
  const merged = M * K >= MERGE_THRESHOLD;

  const holes = useMemo<WizardHole[]>(() => {
    const list: WizardHole[] = [];
    if (!name.trim()) list.push({ id: 'name', text: t('bench.wizard.holeName') });
    // сервер требует непустую подпись кандидата (BenchSuiteValidator) — макетный паттерн дыр
    if (variants.some((v) => !v.label.trim())) list.push({ id: 'label', text: t('bench.wizard.holeLabel') });
    // пустой пин = флоу не загрузились/не выбраны; дублем считаются только одинаковые НЕпустые
    if (variants.some((v) => !v.flow)) list.push({ id: 'pins', text: t('bench.wizard.holeFlows') });
    // модель обязательна, когда каталог моделей агента доступен; без каталога — не блокируем
    if (modelOptions.length > 0 && variants.some((v) => !v.model)) {
      list.push({ id: 'model', text: t('bench.wizard.holeModel') });
    }
    // судейский список фильтруется тегом benchmark_judge — пустым он бывает, когда тега нет ни у кого
    if (!judgeFlow) list.push({ id: 'judge', text: t('bench.wizard.holeJudge') });
    if (!projectId) list.push({ id: 'project', text: t('bench.wizard.holeProject') });
    else if (!M) list.push({ id: 'tasks', text: t('bench.wizard.holeTasks') });
    return list;
  }, [name, variants, projectId, M, modelOptions, judgeFlow, t]);

  const { dupIdx, dupPin } = useMemo(() => {
    const pins = variants.map((v) => v.flow);
    const idx = variants
      .map((v, i) => (v.flow && pins.indexOf(v.flow) !== pins.lastIndexOf(v.flow) ? i : -1))
      .filter((i) => i >= 0);
    return { dupIdx: idx, dupPin: idx.length ? variants[idx[0]!]!.flow : null };
  }, [variants]);

  const ready = holes.length === 0 && dupIdx.length === 0 && K >= MIN_VARIANTS;
  const needText = useMemo(() => {
    const parts: string[] = [];
    if (K < MIN_VARIANTS) parts.push(t('bench.wizard.kGuard'));
    if (holes.length) parts.push(`${t('bench.wizard.need')} ${holes.map((h) => h.text).join(' · ')}`);
    if (dupIdx.length) parts.push(`${t('bench.wizard.dupPin')} ${dupPin}`);
    return parts.join(' · ') || t('bench.wizard.needOk');
  }, [K, holes, dupIdx, dupPin, t]);

  const filteredTasks = useMemo(() => {
    const q = filter.q.trim().toLowerCase();
    return projectTasks.filter(
      (t) =>
        (!q || `${t.title} ${t.taskKey}`.toLowerCase().includes(q)) &&
        (!filter.tag || t.tags.includes(filter.tag)) &&
        (!filter.diff || t.diff === filter.diff),
    );
  }, [projectTasks, filter]);

  const tagOptions = useMemo(
    () => Array.from(new Set(projectTasks.flatMap((t) => t.tags))).sort(),
    [projectTasks],
  );

  const taskMap = useMemo(() => new Map(projectTasks.map((t) => [t.id, t])), [projectTasks]);

  // ───────── действия ─────────

  const changeName = useCallback((value: string) => {
    setName(value);
    setNameTouched(true);
  }, []);

  const setVariantLabel = useCallback((index: number, label: string) => {
    setVariants((vs) => vs.map((v, i) => (i === index ? { ...v, label } : v)));
  }, []);

  const setVariantFlow = useCallback((index: number, flow: string) => {
    setVariants((vs) => vs.map((v, i) => (i === index ? { ...v, flow } : v)));
  }, []);

  const setVariantModel = useCallback((index: number, model: string | null) => {
    setVariants((vs) => vs.map((v, i) => (i === index ? { ...v, model } : v)));
  }, []);

  const addVariant = useCallback(() => {
    setVariants((vs) =>
      vs.length >= MAX_VARIANTS
        ? vs
        : [...vs, { label: '', flow: flowPins[0] ?? '', model: null }],
    );
  }, [flowPins]);

  const removeVariant = useCallback((index: number) => {
    setVariants((vs) => (vs.length <= MIN_VARIANTS ? vs : vs.filter((_, i) => i !== index)));
  }, []);

  // Медленный ответ прошлого проекта не должен затирать задачи текущего.
  const projectSeq = useRef(0);
  const changeProject = useCallback((id: string) => {
    const seq = ++projectSeq.current;
    setProjectId(id);
    setFilter({ q: '', tag: '', diff: '' });
    setTaskIds([]);
    setProjectTasks([]);
    if (!id) return;
    setTasksLoading(true);
    listProjectTasks(id)
      .then((list) => {
        if (seq !== projectSeq.current) return;
        setProjectTasks(list);
        const selected = list.slice(0, MAX_TASKS).map((t) => t.id);
        if (selected.length < list.length) {
          message.warning(t('bench.wizard.tasksCapped', { max: MAX_TASKS }));
        }
        setTaskIds(selected);
      })
      .catch((err: unknown) => {
        if (seq !== projectSeq.current) return;
        message.errorFrom(err, t('bench.wizard.loadTasksFailed'));
      })
      .finally(() => {
        if (seq === projectSeq.current) setTasksLoading(false);
      });
  }, [t]);

  const toggleTask = useCallback((id: string) => {
    setTaskIds((ts) => (ts.includes(id) ? ts.filter((x) => x !== id) : [...ts, id]));
  }, []);

  const selectAllFiltered = useCallback(() => {
    const union = Array.from(new Set([...taskIds, ...filteredTasks.map((t) => t.id)]));
    if (union.length > MAX_TASKS) {
      message.warning(t('bench.wizard.tasksCapped', { max: MAX_TASKS }));
      setTaskIds(union.slice(0, MAX_TASKS));
      return;
    }
    setTaskIds(union);
  }, [taskIds, filteredTasks, t]);

  const clearTasks = useCallback(() => setTaskIds([]), []);

  const askConfirm = useCallback(() => {
    if (!ready || submitting) return;
    setConfirming(true);
    clearConfirmTimer();
    confirmTimer.current = window.setTimeout(() => setConfirming(false), CONFIRM_TIMEOUT_MS);
  }, [ready, submitting]);

  const cancelConfirm = useCallback(() => {
    clearConfirmTimer();
    setConfirming(false);
  }, []);

  const submit = useCallback(async (): Promise<string | null> => {
    if (!ready || submitting || submittedId) return null;
    setSubmitting(true);
    try {
      const payload: SuiteCreatePayload = {
        name: name.trim(),
        projectId,
        gates,
        judgeFlow,
        variants: variants.map((v) => pinToVariantInput(v.flow, v.label.trim(), v.model)),
        taskIds,
      };
      const suite = await createSuite(payload);
      clearConfirmTimer();
      setConfirming(false);
      setSubmittedId(suite.id);
      return suite.id;
    } catch (err) {
      message.errorFrom(err, t('bench.wizard.createFailed'));
      return null;
    } finally {
      setSubmitting(false);
    }
  }, [ready, submitting, submittedId, name, projectId, gates, judgeFlow, variants, taskIds, t]);

  return {
    // данные
    flowOptions: flowPins,
    modelOptions,
    projects,
    projectTasks,
    taskIds,
    tasksLoading,
    taskMap,
    judgeOptions,
    // форма
    name,
    nameTouched,
    variants,
    gates,
    judgeFlow,
    projectId,
    filter,
    // производные
    K,
    M,
    runs,
    merged,
    holes,
    dupIdx,
    dupPin,
    ready,
    needText,
    filteredTasks,
    tagOptions,
    // режимы
    confirming,
    submitting,
    submittedId,
    // действия
    changeName,
    setVariantLabel,
    setVariantFlow,
    setVariantModel,
    addVariant,
    removeVariant,
    setGates,
    setJudgeFlow,
    changeProject,
    setFilter,
    toggleTask,
    selectAllFiltered,
    clearTasks,
    askConfirm,
    cancelConfirm,
    submit,
  };
}

export type UseWizardResult = ReturnType<typeof useWizard>;
