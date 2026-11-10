import { useCallback, useEffect, useMemo, useState } from 'react';
import { Alert, Button, Card, Checkbox, Collapse, Empty, Input, Select, Space, Spin, Table, Tooltip, Typography } from 'antd';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import { listProjects, type Project } from '@domains/project/projects/api/projectsApi';
import { fetchExternalGatePreflight, fetchFlows, preflightRunModels,
  type ExternalGatePreflightNode } from '@domains/runtime/run-launch/api/runLaunchApi';
import { parseFlowSnapshot } from '@domains/runtime/run-launch/hooks/runLaunchHelpers';
import { collectRequiredEnvVarsFromNodes } from '@shared/lib/envVariables';
import type { CodingAgentModel } from '@domains/runtime/run-launch/model/types';
import { fetchFlowVersion, fetchVersions, querySkills, querySubagents } from '@domains/runtime/flow-editor/api';
import type { CatalogItem } from '@domains/runtime/lib/types';
import type { PipelineFlow } from '@domains/project/pipeline';
import {
  addBasketCase, copyBasket, createBasket, createBenchmark, getBenchmark, getJudgeDefaults, launchBenchmark, listSources,
  removeBasketCase, updateBenchmark,
  type Basket, type DraftPayload, type JudgeDefaults, type SourceRun,
} from '../api/benchmarkApi';
import { BenchmarkBadge } from './BenchmarkShared';
import './benchmark.css';

const steps = ['flows', 'basket', 'gates', 'judge', 'review', 'results'] as const;

interface DraftState {
  projectId?: string;
  referenceFlow?: string;
  challengerFlow?: string;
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
  return { aliases: [], env: {}, configuredEnvKeys: [], externalGateBindings: {}, gateMode: 'AUTOMATIC',
    judgeName: defaultJudgeName, judgeModel: '', additionalInstruction: '', skills: [], subagents: [],
    additionalSchemaJson: '' };
}

function refs(value: string[] | string | undefined): string[] {
  return Array.isArray(value) ? value : typeof value === 'string'
    ? value.split(',').map((item) => item.trim()).filter(Boolean) : [];
}

export function BenchmarkWizardPage(): JSX.Element {
  const { t, i18n } = useTranslation();
  const dateLocale = i18n.resolvedLanguage?.startsWith('ru') ? 'ru-RU' : 'en-US';
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const benchmarkId = searchParams.get('benchmarkId');
  const [step, setStep] = useState(0);
  const [draft, setDraft] = useState<DraftState>(() => initial(t('benchRebuild.finalJudge')));
  const [judgeDefaults, setJudgeDefaults] = useState<JudgeDefaults | null>(null);
  const [projects, setProjects] = useState<Project[]>([]);
  const [flows, setFlows] = useState<PipelineFlow[]>([]);
  const [requiredEnvVars, setRequiredEnvVars] = useState<string[]>([]);
  const [envFlow, setEnvFlow] = useState<string | null>(null);
  const [envLoading, setEnvLoading] = useState(false);
  const [envError, setEnvError] = useState<string | null>(null);
  const [gateNodes, setGateNodes] = useState<ExternalGatePreflightNode[]>([]);
  const [gatePreflightFor, setGatePreflightFor] = useState<string | null>(null);
  const [gateLoading, setGateLoading] = useState(false);
  const [gateError, setGateError] = useState<string | null>(null);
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
            challengerFlow: definition.config.challengerFlow, aliases: definition.basket.aliases,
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
    if (!flow) { setRequiredEnvVars([]); setEnvFlow(null); return; }
    let active = true;
    setEnvLoading(true); setEnvError(null); setEnvFlow(null);
    fetchFlowVersion(flow.flow_id, flow.version || '')
      .then((details) => {
        if (!active) return;
        setRequiredEnvVars(collectRequiredEnvVarsFromNodes(parseFlowSnapshot(details.flow_yaml).rawNodes));
        setEnvFlow(draft.challengerFlow || null);
      })
      .catch((cause) => { if (active) setEnvError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed')); })
      .finally(() => { if (active) setEnvLoading(false); });
    return () => { active = false; };
  }, [flows, draft.challengerFlow, t]);

  useEffect(() => {
    if (!draft.projectId || !draft.challengerFlow) {
      setGateNodes([]); setGatePreflightFor(null); return;
    }
    const controller = new AbortController();
    setGateLoading(true); setGateError(null); setGateNodes([]); setGatePreflightFor(null);
    fetchExternalGatePreflight(draft.projectId, draft.challengerFlow, controller.signal,
      flows.find((flow) => flow.canonical_name === draft.challengerFlow)?.status?.toLowerCase() === 'draft')
      .then((nodes) => {
        if (!controller.signal.aborted) {
          setGateNodes(nodes);
          setGatePreflightFor(`${draft.projectId}\u0000${draft.challengerFlow}`);
        }
      })
      .catch((cause) => { if (!controller.signal.aborted) setGateError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed')); })
      .finally(() => { if (!controller.signal.aborted) setGateLoading(false); });
    return () => controller.abort();
  }, [draft.projectId, draft.challengerFlow, flows, t]);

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
  const gateReady = gatePreflightFor === `${draft.projectId}\u0000${draft.challengerFlow}`
    && !gateLoading && !gateError && gateNodes.every((node) => (node.status === 'ok'
      && (!draft.externalGateBindings[node.node_id] || node.active_adapters.some(
        (adapter) => adapter.id === draft.externalGateBindings[node.node_id])))
      || (node.status === 'choice_required' && node.active_adapters.some(
        (adapter) => adapter.id === draft.externalGateBindings[node.node_id])));
  const canContinue = step === 0 ? Boolean(draft.projectId && draft.referenceFlow && draft.challengerFlow
      && draft.aliases.length && envReady && gateReady)
    : step === 1 ? Boolean(basket?.cases.length)
      : step === 3 ? Boolean(judgeDefaults && !modelsLoading && !modelsError && !catalogLoading && !catalogError
        && models.some((model) => model.model_id === draft.judgeModel)
        && draft.skills.every((ref) => skillOptions.some((option) => option.value === ref))
        && draft.subagents.every((ref) => subagentOptions.some((option) => option.value === ref))) : true;

  const changeScope = (patch: Partial<DraftState>): void => {
    setBasket(null); setSources([]);
    update({ ...patch, basketId: undefined, externalGateBindings: {} });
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
    if (!basket?.cases.length || !draft.challengerFlow || !envReady || !gateReady) return;
    setBusy(true); setError(null);
    try {
      const payload: DraftPayload = {
        basketId: basket.id, challengerFlow: draft.challengerFlow, gateMode: draft.gateMode,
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

  const sourceColumns = [
    { title: t('benchRebuild.case'), key: 'run', render: (_: unknown, source: SourceRun) =>
      <div><Checkbox checked={selected.has(source.runId)} disabled={busy}
        onChange={(event) => void toggleSource(source, event.target.checked)}><strong>{source.runId.slice(0, 8)}</strong></Checkbox>
        <small>{source.featureRequest}</small></div> },
    { title: t('benchRebuild.completedAt'), dataIndex: 'finishedAt', key: 'finishedAt',
      render: (value: string) => new Date(value).toLocaleString(dateLocale) },
    { title: t('benchRebuild.flow'), dataIndex: 'flow', key: 'flow', render: (value: string) => <span className="bm-code">{value}</span> },
    { title: t('benchRebuild.health'), key: 'health', render: (_: unknown, source: SourceRun) =>
      selected.has(source.runId) ? <BenchmarkBadge value="HEALTHY" /> : <span>{t('benchRebuild.checkOnAdd')}</span> },
  ];

  return <div className="bm-page bm-wizard">
    <HeaderActionsPortal>
      <Space>
        <Button disabled={step === 0 || busy} onClick={() => setStep((value) => Math.max(0, value - 1))}>{t('benchRebuild.back')}</Button>
        {step < steps.length - 1 ? <Button className="bm-primary" type="primary" disabled={!canContinue || busy}
          onClick={() => setStep((value) => value + 1)}>{t('benchRebuild.continue')}</Button> : <>
          <Button disabled={!canContinue || busy} onClick={() => void save(false)}>{t('benchRebuild.saveDraft')}</Button>
          <Button className="bm-primary" type="primary" loading={busy} disabled={!canContinue}
            onClick={() => void save(true)}>{t('benchRebuild.saveLaunch')}</Button>
        </>}
      </Space>
    </HeaderActionsPortal>
    {error && <Alert type="error" showIcon message={error} closable onClose={() => setError(null)} />}
    <div className="bm-layout">
      <Card className="bm-sidebar" title={t('benchRebuild.steps')}>
        {steps.map((name, index) => <button type="button" key={name} className={index === step ? 'active' : ''}
          onClick={() => { if (index <= step || canContinue) setStep(index); }}>
          <b>{index + 1}</b><span>{t(`benchRebuild.step.${name}`)}</span>
        </button>)}
      </Card>
      <Card className="bm-main" title={<><small>{t('benchRebuild.stepNumber', { current: step + 1, total: steps.length })}</small>
        <h2>{t(`benchRebuild.step.${steps[step]}`)}</h2></>} extra={comparisonMode && step > 0 ? <BenchmarkBadge value={comparisonMode} /> : null}>
        {loading ? <Spin /> : step === 0 ? <div className="bm-flow-grid">
          <div className="bm-field bm-span-2"><label>{t('benchRebuild.project')}</label><Select showSearch optionFilterProp="label"
            disabled={Boolean(draft.benchmarkId)}
            value={draft.projectId} onChange={(value) => { const next = projects.find((item) => item.id === value);
              changeScope({ projectId: value, aliases: (next?.repositories || []).map((repo) => repo.alias).filter((alias): alias is string => Boolean(alias)) }); }}
            options={projects.map((item) => ({ value: item.id, label: item.name }))} /></div>
          <div className="bm-field"><label>{t('benchRebuild.flow1Reference')}</label><Select showSearch optionFilterProp="label" value={draft.referenceFlow}
            onChange={(value) => changeScope({ referenceFlow: value })} options={referenceFlowOptions} /></div>
          <div className="bm-field"><label>{t('benchRebuild.flow2Challenger')}{challengerIsDraft && <Tooltip title={t('benchRebuild.draftFlowWarning')}>
            <span role="img" aria-label={t('benchRebuild.draftFlowWarning')} style={{ marginLeft: 6, cursor: 'help' }}>ⓘ</span>
          </Tooltip>}</label><Select showSearch optionFilterProp="label" value={draft.challengerFlow}
            onChange={(value) => update({ challengerFlow: value, env: {}, configuredEnvKeys: [], externalGateBindings: {} })} options={flowOptions} /></div>
          <div className="bm-field bm-span-2"><label>{t('benchRebuild.aliases')}</label><Select mode="multiple" value={draft.aliases}
            onChange={(value) => changeScope({ aliases: value })}
            options={aliases.map((alias) => ({ value: alias, label: alias }))} />
            <small>{t('benchRebuild.aliasHint')}</small></div>
          {envLoading && <Spin />}
          {envError && <Alert className="bm-span-2" type="error" showIcon message={envError} />}
          {requiredEnvVars.length > 0 && envFlow === draft.challengerFlow && <div className="bm-field bm-span-2">
            <label>{t('runLaunch.envVarsTitle')}</label>
            <div className="bm-flow-grid">{requiredEnvVars.map((key) => <div className="bm-field" key={key}>
              <label htmlFor={`benchmark-env-${key}`}>{`env.${key}`}</label>
              <Input id={`benchmark-env-${key}`} value={draft.env[key] || ''}
                placeholder={draft.configuredEnvKeys.includes(key) ? t('benchRebuild.envAlreadySet') : undefined}
                onChange={(event) => update({ env: { ...draft.env, [key]: event.target.value },
                  configuredEnvKeys: event.target.value.trim() ? draft.configuredEnvKeys
                    : draft.configuredEnvKeys.filter((configured) => configured !== key) })} />
            </div>)}</div>
          </div>}
          {gateLoading && <Spin />}
          {gateError && <Alert className="bm-span-2" type="error" showIcon message={gateError} />}
          {gateNodes.length > 0 && <div className="bm-field bm-span-2">
            <label>{t('runLaunch.externalGatesTitle')}</label>
            {gateNodes.map((node) => node.status === 'missing'
              ? <Alert key={node.node_id} type="error" showIcon message={t('runLaunch.externalGateMissing', {
                nodeId: node.node_id, adapterType: node.adapter_type })} />
              : <div className="bm-field" key={node.node_id}><label>{node.node_id}</label>
                <Select value={node.status === 'ok' ? node.active_adapters[0]?.id : draft.externalGateBindings[node.node_id]}
                  disabled={node.status === 'ok'} placeholder={t('runLaunch.externalGatePlaceholder')}
                  onChange={(value) => update({ externalGateBindings: { ...draft.externalGateBindings, [node.node_id]: value } })}
                  options={node.active_adapters.map((adapter) => ({ value: adapter.id, label: adapter.display_name }))} />
              </div>)}
          </div>}
        </div> : step === 1 ? <>
          <p className="bm-muted">{draft.referenceFlow} · {draft.aliases.join(', ')} · {t('benchRebuild.workspaceRequired')}</p>
          {sources.length ? <Table rowKey="runId" columns={sourceColumns} dataSource={sources} pagination={{ pageSize: 10 }} scroll={{ x: 760 }} />
            : <Empty description={t('benchRebuild.noEligibleSources')} />}
          <p className="bm-muted">{t('benchRebuild.selectedCount', { count: basket?.cases.length || 0 })}</p>
        </> : step === 2 ? <div className="bm-choice-grid">
          {(['AUTOMATIC', 'MANUAL'] as const).map((mode) => <button type="button" key={mode}
            className={draft.gateMode === mode ? 'bm-choice selected' : 'bm-choice'} onClick={() => update({ gateMode: mode })}>
            <strong>{t(`benchRebuild.gate.${mode}.title`)}</strong><p>{t(`benchRebuild.gate.${mode}.description`)}</p>
            <BenchmarkBadge value={mode} />
          </button>)}
        </div> : step === 3 ? <div className="bm-judge-fields">
          <div className="bm-flow-grid">
            <div className="bm-field"><label>{t('benchRebuild.judgeName')}</label><Input value={draft.judgeName} onChange={(e) => update({ judgeName: e.target.value })} /></div>
            <div className="bm-field"><label>{t('benchRebuild.judgeModel')}</label><Select showSearch optionFilterProp="label"
              loading={modelsLoading} disabled={modelsLoading || Boolean(modelsError)} value={draft.judgeModel || undefined}
              onChange={(value) => update({ judgeModel: value })}
              options={models.map((model) => ({ value: model.model_id,
                label: model.name ? `${model.name} (${model.model_id})` : model.model_id,
                title: model.description || undefined }))} placeholder={t('benchRebuild.modelId')} /></div>
          </div>
          {modelsError && <Alert type="error" showIcon message={t('benchRebuild.modelsUnavailable')}
            description={modelsError} action={<Button size="small" onClick={() => setModelsReload((value) => value + 1)}>{t('common.retry')}</Button>} />}
          {!modelsLoading && !modelsError && models.length === 0 && <Alert type="warning" showIcon
            message={t('benchRebuild.modelsUnavailable')} />}
          {catalogError && <Alert type="error" showIcon message={t('benchRebuild.catalogUnavailable')}
            description={catalogError} action={<Button size="small" onClick={() => setCatalogReload((value) => value + 1)}>{t('common.retry')}</Button>} />}
          <div className="bm-flow-grid">
            <div className="bm-field"><label>{t('nav.skills')}</label><Select mode="multiple" showSearch optionFilterProp="label"
              loading={catalogLoading} disabled={catalogLoading || Boolean(catalogError)} value={draft.skills}
              onChange={(value: string[]) => update({ skills: value })} options={skillOptions}
              placeholder={t('benchRebuild.selectJudgeSkills')} /></div>
            <div className="bm-field"><label>{t('nav.subagents')}</label><Select mode="multiple" showSearch optionFilterProp="label"
              loading={catalogLoading} disabled={catalogLoading || Boolean(catalogError)} value={draft.subagents}
              onChange={(value: string[]) => update({ subagents: value })} options={subagentOptions}
              placeholder={t('benchRebuild.selectJudgeSubagents')} /></div>
          </div>
          <div className="bm-field"><label>{t('benchRebuild.additionalJudgeInstruction')}</label>
            <Input.TextArea rows={5} value={draft.additionalInstruction}
              onChange={(e) => update({ additionalInstruction: e.target.value })} /></div>
          <div className="bm-field"><label>{t('benchRebuild.additionalJudgeSchema')}</label>
            <Input.TextArea rows={6} value={draft.additionalSchemaJson}
              onChange={(e) => update({ additionalSchemaJson: e.target.value })}
              placeholder={t('benchRebuild.additionalSchemaHint')} /></div>
          <Collapse items={[
            { key: 'instruction', label: t('benchRebuild.baseJudgeInstruction'),
              children: <pre className="bm-readonly-text">{judgeDefaults?.instruction || ''}</pre> },
            { key: 'schema', label: t('benchRebuild.baseJudgeSchema'),
              children: <pre className="bm-readonly-text">{judgeDefaults?.schemaJson || ''}</pre> },
          ]} />
          <Typography.Text type="secondary">{t('benchRebuild.judgeInputHint')}</Typography.Text>
        </div> : step === 4 ? <div className="bm-review-grid">
          <Card title={t('benchRebuild.comparison')}><dl>
            <dt>{t('benchRebuild.referenceFlow')}</dt><dd>{draft.referenceFlow}</dd><dt>{t('benchRebuild.challengerFlow')}</dt><dd>{draft.challengerFlow}</dd>
            <dt>{t('benchRebuild.modeGates')}</dt><dd><BenchmarkBadge value={comparisonMode} /><BenchmarkBadge value={draft.gateMode} /></dd>
            <dt>{t('benchRebuild.aliases')}</dt><dd>{draft.aliases.join(', ')}</dd>
            {requiredEnvVars.length > 0 && <><dt>{t('runLaunch.envVarsTitle')}</dt><dd>{requiredEnvVars.join(', ')}</dd></>}
            {gateNodes.length > 0 && <><dt>{t('runLaunch.externalGatesTitle')}</dt>
              <dd>{gateNodes.map((node) => `${node.node_id}: ${draft.externalGateBindings[node.node_id]
                || node.active_adapters[0]?.display_name || '—'}`).join(', ')}</dd></>}
          </dl></Card>
          <Card title={t('benchRebuild.setAndJudge')}><dl><dt>{t('benchRebuild.basket')}</dt><dd>{basket?.id}</dd>
            <dt>{t('benchRebuild.cases')}</dt><dd>{basket?.cases.length || 0}</dd>
            <dt>{t('benchRebuild.finalJudge')}</dt><dd>{draft.judgeName} · {draft.judgeModel}</dd></dl></Card>
        </div> : <Alert type="info" showIcon message={t('benchRebuild.noScoresYet')}
          description={t('benchRebuild.resultsAfterEvaluation')} />}
      </Card>
    </div>
  </div>;
}
