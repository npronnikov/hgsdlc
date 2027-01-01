import { useCallback, useEffect, useMemo, useState } from 'react';
import { setBenchmarkLiveState, useAssistantDraftSave } from '@domains/assistant';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { listProjects, type Project } from '@domains/project/projects';
import { fetchFlows, preflightRunModels, parseFlowSnapshot, useExternalGatePreflight, externalGateLaunchReady,
  type CodingAgentModel } from '@domains/runtime/run-launch';
import { collectRequiredEnvVarsFromNodes, type EnvField } from '@shared/lib/envVariables';
import { fetchFlowVersion, fetchVersions, querySkills, querySubagents } from '@domains/runtime/flow-editor';
import type { CatalogItem } from '@domains/runtime/lib';
import type { PipelineFlow } from '@domains/project/pipeline';
import {
  addBasketCase, copyBasket, createBasket, createBenchmark, getBenchmark, getJudgeDefaults, launchBenchmark, listSources,
  removeBasketCase, updateBenchmark,
} from '../api/benchmarkApi';
import { useBenchmarkCandidatePreflight } from './useBenchmarkCandidatePreflight';
import type { Basket, DraftPayload, JudgeDefaults, SourceRun } from '../model/benchmarkTypes';

interface DraftState {
  projectId?: string;
  referenceFlow?: string;
  challengerFlow?: string;
  runModel: string;
  aliases: string[];
  env: Record<string, string>;
  configuredEnvKeys: string[];
  externalGateBindings: Record<string, string>;
  basketId?: string;
  gateMode: 'AUTOMATIC' | 'MANUAL';
  judgeName: string;
  judgeModel: string;
  judgeLanguage?: 'ru' | 'en';
  additionalInstruction: string;
  skills: string[];
  subagents: string[];
  additionalSchemaJson: string;
  benchmarkId?: string;
  benchmarkVersion?: number;
  savedBasketId?: string;
}

function initial(defaultJudgeName: string): DraftState {
  return { runModel: '', aliases: [], env: {}, configuredEnvKeys: [], externalGateBindings: {}, gateMode: 'AUTOMATIC',
    judgeName: defaultJudgeName, judgeModel: '', additionalInstruction: '', skills: [], subagents: [],
    additionalSchemaJson: '' };
}

function refs(value: string[] | string | undefined): string[] {
  return Array.isArray(value) ? value : typeof value === 'string'
    ? value.split(',').map((item) => item.trim()).filter(Boolean) : [];
}

export function useBenchmarkWizard() {
  const { t, i18n } = useTranslation();
  const navigate = useNavigate();
  const bindDraft = useAssistantDraftSave();
  const [searchParams] = useSearchParams();
  const benchmarkId = searchParams.get('benchmarkId');
  const [step, setStep] = useState(0);
  const [draft, setDraft] = useState<DraftState>(() => initial(t('benchRebuild.finalJudge')));
  const [judgeDefaults, setJudgeDefaults] = useState<JudgeDefaults | null>(null);
  const [projects, setProjects] = useState<Project[]>([]);
  const [flows, setFlows] = useState<PipelineFlow[]>([]);
  const [requiredEnvVars, setRequiredEnvVars] = useState<string[]>([]);
  const [envFields, setEnvFields] = useState<EnvField[]>();
  const [candidateNodes, setCandidateNodes] = useState<Record<string, unknown>[]>([]);
  const [envFlow, setEnvFlow] = useState<string | null>(null);
  const [envLoading, setEnvLoading] = useState(false);
  const [envError, setEnvError] = useState<string | null>(null);
  const [basket, setBasket] = useState<Basket | null>(null);
  const [sources, setSources] = useState<SourceRun[]>([]);
  const [busy, setBusy] = useState(false);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [models, setModels] = useState<CodingAgentModel[]>([]);
  const [modelsLoading, setModelsLoading] = useState(false);
  const [modelsError, setModelsError] = useState<string | null>(null);
  const [modelsReload, setModelsReload] = useState(0);
  const [skillsCatalog, setSkillsCatalog] = useState<CatalogItem[]>([]);
  const [subagentsCatalog, setSubagentsCatalog] = useState<CatalogItem[]>([]);
  const [catalogLoading, setCatalogLoading] = useState(false);
  const [catalogError, setCatalogError] = useState<string | null>(null);
  const [catalogReload, setCatalogReload] = useState(0);

  const update = useCallback((patch: Partial<DraftState>) => setDraft((current) => ({ ...current, ...patch })), []);
  useEffect(() => {
    let active = true;
    const language = i18n.resolvedLanguage?.startsWith('en') ? 'en' : 'ru';
    setJudgeDefaults(null);
    getJudgeDefaults(language).then((value) => { if (active) setJudgeDefaults(value); })
      .catch((cause) => { if (active) setError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed')); });
    return () => { active = false; };
  }, [i18n.resolvedLanguage, t]);

  useEffect(() => {
    let active = true;
    Promise.all([listProjects(), fetchFlows()]).then(async ([projectData, flowData]) => {
      const versions = await Promise.all(flowData.map(async (flow) => {
        const allVersions = await fetchVersions(flow.flow_id);
        return ['published', 'draft'].flatMap((status) => {
          const version = allVersions.find((item) => item.status.toLowerCase() === status);
          return version ? [{ ...flow, ...version }] : [];
        });
      }));
      if (!active) return;
      setProjects(projectData);
      setFlows(versions.flat());
      if (benchmarkId) {
        try {
          const definition = await getBenchmark(benchmarkId);
          if (!active) return;
          setBasket(definition.basket);
          setDraft({ projectId: definition.projectId, referenceFlow: definition.basket.referenceFlow,
            challengerFlow: definition.config.challengerFlow, runModel: definition.config.runModel || '', aliases: definition.basket.aliases,
            env: {}, configuredEnvKeys: definition.envKeys || [],
            externalGateBindings: definition.config.externalGateBindings || {},
            basketId: definition.basket.id, gateMode: definition.config.gateMode,
            judgeName: definition.config.judgeName || t('benchRebuild.finalJudge'),
            judgeModel: definition.config.judgeModel || '', judgeLanguage: definition.config.language,
            additionalInstruction: definition.config.additionalInstruction || '',
            skills: refs(definition.config.skills), subagents: refs(definition.config.subagents),
            additionalSchemaJson: definition.config.additionalSchemaJson || '',
            benchmarkId: definition.id, benchmarkVersion: definition.resourceVersion,
            savedBasketId: definition.basket.id });
        } catch (cause) { setError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed')); }
      }
    }).catch((cause) => setError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed')))
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  // Initial configuration is read once; subsequent edits should not re-fetch catalog data.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    const flow = flows.find((item) => item.canonical_name === draft.challengerFlow);
    if (!flow) { setRequiredEnvVars([]); setEnvFields(undefined); setCandidateNodes([]); setEnvFlow(null); return; }
    let active = true;
    setEnvLoading(true); setEnvError(null); setEnvFlow(null); setCandidateNodes([]);
    fetchFlowVersion(flow.flow_id, flow.version || '')
      .then((details) => {
        if (!active) return;
        const { rawNodes: nodes, snapshot } = parseFlowSnapshot(details.flow_yaml);
        setCandidateNodes(nodes);
        setEnvFields(snapshot?.env_fields);
        setRequiredEnvVars(collectRequiredEnvVarsFromNodes(nodes));
        setEnvFlow(draft.challengerFlow || null);
      })
      .catch((cause) => { if (active) setEnvError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed')); })
      .finally(() => { if (active) setEnvLoading(false); });
    return () => { active = false; };
  }, [flows, draft.challengerFlow, t]);

  const challenger = flows.find((flow) => flow.canonical_name === draft.challengerFlow);
  const candidatePreflight = useBenchmarkCandidatePreflight(draft.projectId || null,
    challenger ? draft.challengerFlow || null : null, challenger?.status?.toLowerCase() === 'draft');
  useEffect(() => {
    const data = candidatePreflight.models.data;
    if (!data) return;
    setDraft((current) => data.available_models.some((model) => model.model_id === current.runModel)
      ? current : { ...current, runModel: data.selected_model });
  }, [candidatePreflight.models.data]);
  const candidateModelReady = Boolean(candidatePreflight.models.data?.available_models.some(
    (model) => model.model_id === draft.runModel));
  const gatePreflight = useExternalGatePreflight(draft.projectId || null,
    challenger ? draft.challengerFlow || null : null, challenger?.status?.toLowerCase() === 'draft');
  const gateCurrent = gatePreflight.resolvedFor === `${draft.projectId}\u0000${draft.challengerFlow}`;
  const gateNodes = gateCurrent ? gatePreflight.nodes : [];
  const gateLoading = gatePreflight.loading;
  const gateError = gatePreflight.error
    ? gatePreflight.error instanceof Error ? gatePreflight.error.message : t('benchRebuild.loadFailed') : null;

  useEffect(() => {
    if (!gateCurrent || gateLoading || gateError) return;
    setDraft((current) => {
      const bindings = Object.fromEntries(gatePreflight.nodes.flatMap((node) => {
        const selected = node.active_adapters.find((adapter) => adapter.id === current.externalGateBindings[node.node_id]);
        const adapter = selected || (node.status === 'ok' ? node.active_adapters[0] : undefined);
        return adapter ? [[node.node_id, adapter.id]] : [];
      }));
      return JSON.stringify(bindings) === JSON.stringify(current.externalGateBindings)
        ? current : { ...current, externalGateBindings: bindings };
    });
  }, [gateCurrent, gateLoading, gateError, gatePreflight.nodes]);

  useEffect(() => {
    if (step !== 1 || !draft.projectId || !draft.referenceFlow || !draft.aliases.length) return;
    let active = true;
    listSources(draft.projectId, draft.referenceFlow, draft.aliases)
      .then((value) => { if (active) setSources(value); })
      .catch((cause) => { if (active) setError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed')); });
    return () => { active = false; };
  }, [step, draft.projectId, draft.referenceFlow, draft.aliases, t]);

  useEffect(() => {
    if (step !== 3 || !draft.projectId || !draft.challengerFlow) return;
    const controller = new AbortController();
    setModelsLoading(true); setModelsError(null); setModels([]);
    preflightRunModels(draft.projectId, draft.challengerFlow, undefined, controller.signal,
      flows.find((flow) => flow.canonical_name === draft.challengerFlow)?.status?.toLowerCase() === 'draft')
      .then((result) => {
        if (controller.signal.aborted) return;
        setModels(result.available_models);
        setDraft((current) => ({ ...current, judgeModel: result.available_models.some((model) => model.model_id === current.judgeModel)
          ? current.judgeModel : result.selected_model }));
      })
      .catch((cause) => { if (!controller.signal.aborted) setModelsError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed')); })
      .finally(() => { if (!controller.signal.aborted) setModelsLoading(false); });
    return () => controller.abort();
  }, [step, draft.projectId, draft.challengerFlow, flows, modelsReload, t]);

  useEffect(() => {
    if (step !== 3) return;
    let active = true;
    setCatalogLoading(true); setCatalogError(null);
    Promise.all([querySkills(), querySubagents()])
      .then(([skills, subagents]) => { if (active) { setSkillsCatalog(skills); setSubagentsCatalog(subagents); } })
      .catch((cause) => { if (active) setCatalogError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed')); })
      .finally(() => { if (active) setCatalogLoading(false); });
    return () => { active = false; };
  }, [step, catalogReload, t]);

  const project = projects.find((item) => item.id === draft.projectId);
  const aliases = useMemo(() => (project?.repositories || []).map((item) => item.alias).filter((item): item is string => Boolean(item)), [project]);
  const flowOptions = flows.map((flow) => ({ value: flow.canonical_name || flow.flow_id,
    label: `${flow.title || flow.flow_id} · ${flow.canonical_name || flow.flow_id}`
      + (flow.status?.toLowerCase() === 'draft' ? ` (${t('benchRebuild.draftFlowStatus')})` : '') }));
  const referenceFlowOptions = flowOptions.filter((option) =>
    flows.find((flow) => flow.canonical_name === option.value)?.status?.toLowerCase() === 'published');
  const challengerIsDraft = flows.find((flow) => flow.canonical_name === draft.challengerFlow)
    ?.status?.toLowerCase() === 'draft';
  const codingAgent = flows.find((flow) => flow.canonical_name === draft.challengerFlow)?.coding_agent?.toLowerCase() || '';
  const catalogOptions = (items: CatalogItem[]) => items
    .filter((item) => item.canonical && item.status === 'published'
      && (!item.lifecycleStatus || item.lifecycleStatus === 'active')
      && (!codingAgent || item.codingAgent?.toLowerCase() === codingAgent))
    .map((item) => ({ value: item.canonical, label: `${item.name} · ${item.version}`, title: item.description }));
  const skillOptions = catalogOptions(skillsCatalog);
  const subagentOptions = catalogOptions(subagentsCatalog);
  const selected = new Set(basket?.cases.map((item) => item.sourceRunId) || []);
  const comparisonMode = draft.referenceFlow && draft.challengerFlow
    ? (flows.find((flow) => flow.canonical_name === draft.referenceFlow)?.flow_id ===
      flows.find((flow) => flow.canonical_name === draft.challengerFlow)?.flow_id ? 'SELF_FLOW' : 'OTHER_FLOW') : null;

  const envReady = envFlow === draft.challengerFlow && !envLoading && !envError
    && requiredEnvVars.every((key) => Boolean(draft.env[key]?.trim()) || draft.configuredEnvKeys.includes(key));
  const gateReady = gateCurrent && !gateLoading && !gateError
    && externalGateLaunchReady(gateNodes, draft.externalGateBindings);
  const scopeReady = Boolean(draft.projectId && draft.referenceFlow && draft.challengerFlow
    && draft.aliases.length && envReady && gateReady && candidatePreflight.ready && candidateModelReady);
  const canContinue = scopeReady && (step === 0 ? true
    : step === 1 ? Boolean(basket?.cases.length)
      : step === 3 ? Boolean(judgeDefaults && !modelsLoading && !modelsError && !catalogLoading && !catalogError
        && models.some((model) => model.model_id === draft.judgeModel)
        && draft.skills.every((ref) => skillOptions.some((option) => option.value === ref))
        && draft.subagents.every((ref) => subagentOptions.some((option) => option.value === ref))) : true);

  const changeScope = (patch: Partial<DraftState>): void => {
    setBasket(null); setSources([]);
    update({ ...patch, basketId: undefined, ...(patch.projectId !== undefined
      ? { externalGateBindings: {}, env: {}, configuredEnvKeys: [], runModel: '' } : {}) });
  };

  const toggleSource = async (source: SourceRun, checked: boolean): Promise<void> => {
    if (!draft.projectId || !draft.referenceFlow) return;
    setBusy(true); setError(null);
    try {
      let current = basket;
      if (current && draft.savedBasketId === current.id) {
        current = await copyBasket(current.id);
        setBasket(current);
        update({ basketId: current.id });
      }
      if (!current) {
        current = await createBasket(draft.projectId, draft.referenceFlow, draft.aliases);
        update({ basketId: current.id });
      }
      const updated = checked ? await addBasketCase(current.id, source.runId)
        : await removeBasketCase(current.id, current.cases.find((item) => item.sourceRunId === source.runId)!.id);
      setBasket(updated);
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : t('benchRebuild.saveFailed'));
    } finally { setBusy(false); }
  };

  const save = async (launch: boolean): Promise<void> => {
    if (!basket?.cases.length || !draft.challengerFlow || !envReady || !gateReady || !candidatePreflight.ready || !candidateModelReady) return;
    setBusy(true); setError(null);
    try {
      const payload: DraftPayload = {
        basketId: basket.id, challengerFlow: draft.challengerFlow, runModel: draft.runModel, gateMode: draft.gateMode,
        judgeName: draft.judgeName, judgeModel: draft.judgeModel.trim(),
        language: draft.judgeLanguage || judgeDefaults?.language || (i18n.resolvedLanguage?.startsWith('en') ? 'en' : 'ru'),
        additionalInstruction: draft.additionalInstruction.trim(),
        skills: draft.skills, subagents: draft.subagents,
        additionalSchemaJson: draft.additionalSchemaJson.trim() || undefined,
        env: Object.fromEntries(Object.entries(draft.env).filter(([key]) => key.trim())
          .map(([key, value]) => [key.trim(), value.trim()])),
        externalGateBindings: draft.externalGateBindings,
      };
      const saved = draft.benchmarkId && draft.benchmarkVersion != null
        ? await updateBenchmark(draft.benchmarkId, draft.benchmarkVersion, payload)
        : await createBenchmark(payload);
      update({ benchmarkId: saved.id, benchmarkVersion: saved.resourceVersion });
      if (!draft.benchmarkId) await bindDraft(saved.id);
      if (launch) {
        const run = await launchBenchmark(saved.id, saved.resourceVersion, basket.resourceVersion);
        navigate(`/benchmark/runs/${run.id}`);
      } else {
        navigate(`/benchmark/${saved.id}`);
      }
    } catch (cause) {
      setError(cause instanceof Error ? cause.message : t('benchRebuild.saveFailed'));
    } finally { setBusy(false); }
  };

  useEffect(() => {
    setBenchmarkLiveState({ route: '/benchmark/new', context: {
      projectId: draft.projectId, benchmarkId: benchmarkId || undefined,
      step: ['flows', 'basket', 'gates', 'judge', 'review', 'results'][step],
      language: draft.judgeLanguage || judgeDefaults?.language || 'ru',
      draft: {
        referenceFlow: draft.referenceFlow, challengerFlow: draft.challengerFlow, basketId: basket?.id,
        aliases: draft.aliases, runModel: draft.runModel, gateMode: draft.gateMode,
        envKeys: [...new Set([...draft.configuredEnvKeys, ...Object.keys(draft.env)])],
        judge: { name: draft.judgeName, model: draft.judgeModel, skills: draft.skills, subagents: draft.subagents,
          additionalInstruction: draft.additionalInstruction, additionalSchemaJson: draft.additionalSchemaJson },
      },
      validationErrors: [error, envError, gateError, modelsError, catalogError].filter((value): value is string => !!value),
    } });
    return () => setBenchmarkLiveState(null);
  }, [draft, benchmarkId, step, basket?.id, judgeDefaults?.language, error, envError, gateError, modelsError, catalogError]);

  return {
    step, setStep, draft, update, judgeDefaults, projects, flowOptions, referenceFlowOptions, challengerIsDraft,
    aliases, envLoading, envError, requiredEnvVars, envFields, envFlow, gateLoading, gateError, gateNodes, candidatePreflight, candidateNodes, comparisonMode,
    models, modelsLoading, modelsError, setModelsReload, catalogLoading, catalogError, setCatalogReload,
    skillOptions, subagentOptions, basket, sources, busy, loading, error, setError, selected, canContinue,
    changeScope, toggleSource, save,
  };
}
