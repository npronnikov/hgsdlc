import { useCallback, useEffect, useMemo, useState } from 'react';
import { Alert, Button, Card, Checkbox, Empty, Input, Select, Space, Spin, Table, Tabs, Typography } from 'antd';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import { listProjects, type Project } from '@domains/project/projects/api/projectsApi';
import { fetchFlows } from '@domains/runtime/run-launch/api/runLaunchApi';
import type { PipelineFlow } from '@domains/project/pipeline';
import {
  addBasketCase, createBasket, createBenchmarkDraft, getBasket, getBenchmarkReport, listSources,
  removeBasketCase, startBenchmarkRun, updateBenchmarkDraft,
  type Basket, type DraftPayload, type SourceRun,
} from '../api/benchmarkApi';
import { BenchmarkBadge } from './BenchmarkShared';
import './benchmark.css';

const storageKey = 'hgsdlc.benchmark.v3.wizard';
const steps = ['flows', 'basket', 'gates', 'judge', 'review', 'results'] as const;

interface DraftState {
  projectId?: string;
  referenceFlow?: string;
  challengerFlow?: string;
  aliases: string[];
  basketId?: string;
  gateMode: 'AUTOMATIC' | 'MANUAL';
  judgeName: string;
  judgeModel: string;
  judgeInstruction: string;
  skills: string;
  subagents: string;
  schemaJson: string;
  draftRunId?: string;
  draftVersion?: number;
}

function initial(defaultInstruction: string, defaultJudgeName: string): DraftState {
  try {
    const stored = localStorage.getItem(storageKey);
    if (stored) return JSON.parse(stored) as DraftState;
  } catch { /* ignore corrupt local draft */ }
  return { aliases: [], gateMode: 'AUTOMATIC', judgeName: defaultJudgeName, judgeModel: '',
    judgeInstruction: defaultInstruction, skills: '', subagents: '', schemaJson: '' };
}

export function BenchmarkWizardPage(): JSX.Element {
  const { t, i18n } = useTranslation();
  const dateLocale = i18n.resolvedLanguage?.startsWith('ru') ? 'ru-RU' : 'en-US';
  const navigate = useNavigate();
  const [searchParams] = useSearchParams();
  const draftId = searchParams.get('draftId');
  const [step, setStep] = useState(0);
  const [draft, setDraft] = useState<DraftState>(() => initial(t('benchRebuild.defaultJudgeInstruction'), t('benchRebuild.finalJudge')));
  const [projects, setProjects] = useState<Project[]>([]);
  const [flows, setFlows] = useState<PipelineFlow[]>([]);
  const [basket, setBasket] = useState<Basket | null>(null);
  const [sources, setSources] = useState<SourceRun[]>([]);
  const [busy, setBusy] = useState(false);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState<string | null>(null);
  const [judgeTab, setJudgeTab] = useState('instruction');

  const update = useCallback((patch: Partial<DraftState>) => setDraft((current) => ({ ...current, ...patch })), []);
  useEffect(() => { localStorage.setItem(storageKey, JSON.stringify(draft)); }, [draft]);

  useEffect(() => {
    let active = true;
    Promise.all([listProjects(), fetchFlows()]).then(async ([projectData, flowData]) => {
      if (!active) return;
      setProjects(projectData);
      setFlows(flowData.filter((flow) => flow.status?.toLowerCase() === 'published'));
      if (draftId) {
        try {
          const report = await getBenchmarkReport(draftId);
          if (report.run.status !== 'DRAFT' || !report.run.basketId) throw new Error(t('benchRebuild.draftUnavailable'));
          const savedBasket = await getBasket(report.run.basketId);
          if (!active) return;
          setBasket(savedBasket);
          setDraft({ projectId: report.run.projectId, referenceFlow: report.run.referenceFlow,
            challengerFlow: report.run.challengerFlow, aliases: savedBasket.aliases,
            basketId: savedBasket.id, gateMode: report.run.gateMode,
            judgeName: report.judge?.name || t('benchRebuild.finalJudge'), judgeModel: report.judge?.model || '',
            judgeInstruction: report.judge?.instruction || t('benchRebuild.defaultJudgeInstruction'),
            skills: report.judge?.skills.join(', ') || '', subagents: report.judge?.subagents.join(', ') || '',
            schemaJson: report.judge?.schemaJson || '', draftRunId: report.run.id,
            draftVersion: report.run.resourceVersion });
        } catch (cause) { setError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed')); }
      } else if (draft.basketId) {
        try { setBasket(await getBasket(draft.basketId)); }
        catch { update({ basketId: undefined }); }
      }
    }).catch((cause) => setError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed')))
      .finally(() => { if (active) setLoading(false); });
    return () => { active = false; };
  // Initial draft is read once; subsequent edits should not re-fetch catalog data.
  // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  useEffect(() => {
    if (step !== 1 || !draft.projectId || !draft.referenceFlow || !draft.aliases.length) return;
    let active = true;
    listSources(draft.projectId, draft.referenceFlow, draft.aliases)
      .then((value) => { if (active) setSources(value); })
      .catch((cause) => { if (active) setError(cause instanceof Error ? cause.message : t('benchRebuild.loadFailed')); });
    return () => { active = false; };
  }, [step, draft.projectId, draft.referenceFlow, draft.aliases, t]);

  const project = projects.find((item) => item.id === draft.projectId);
  const aliases = useMemo(() => (project?.repositories || []).map((item) => item.alias).filter((item): item is string => Boolean(item)), [project]);
  const flowOptions = flows.map((flow) => ({ value: flow.canonical_name || flow.flow_id,
    label: `${flow.title || flow.flow_id} · ${flow.canonical_name || flow.flow_id}` }));
  const selected = new Set(basket?.cases.map((item) => item.sourceRunId) || []);
  const comparisonMode = draft.referenceFlow && draft.challengerFlow
    ? (flows.find((flow) => flow.canonical_name === draft.referenceFlow)?.flow_id ===
      flows.find((flow) => flow.canonical_name === draft.challengerFlow)?.flow_id ? 'SELF_FLOW' : 'OTHER_FLOW') : null;

  const canContinue = step === 0 ? Boolean(draft.projectId && draft.referenceFlow && draft.challengerFlow && draft.aliases.length)
    : step === 1 ? Boolean(basket?.cases.length)
      : step === 3 ? Boolean(draft.judgeModel.trim() && draft.judgeInstruction.trim()) : true;

  const changeScope = (patch: Partial<DraftState>): void => {
    setBasket(null); setSources([]);
    update({ ...patch, basketId: undefined });
  };

  const toggleSource = async (source: SourceRun, checked: boolean): Promise<void> => {
    if (!draft.projectId || !draft.referenceFlow) return;
    setBusy(true); setError(null);
    try {
      let current = basket;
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
    if (!basket?.cases.length || !draft.challengerFlow) return;
    setBusy(true); setError(null);
    try {
      const payload: DraftPayload = {
        basketId: basket.id, challengerFlow: draft.challengerFlow, gateMode: draft.gateMode,
        judgeName: draft.judgeName, judgeModel: draft.judgeModel.trim(),
        judgeInstruction: draft.judgeInstruction.trim(),
        skills: draft.skills.split(',').map((item) => item.trim()).filter(Boolean),
        subagents: draft.subagents.split(',').map((item) => item.trim()).filter(Boolean),
        schemaJson: draft.schemaJson.trim() || undefined,
      };
      const created = draft.draftRunId && draft.draftVersion != null
        ? await updateBenchmarkDraft(draft.draftRunId, draft.draftVersion, payload)
        : await createBenchmarkDraft(payload);
      update({ draftRunId: created.id, draftVersion: created.resourceVersion });
      if (launch) await startBenchmarkRun(created.id, created.resourceVersion);
      localStorage.removeItem(storageKey);
      navigate(`/benchmark/${created.id}`);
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
        <Button type="link" onClick={() => navigate('/benchmark')}>{t('benchRebuild.cancelDraft')}</Button>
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
            value={draft.projectId} onChange={(value) => { const next = projects.find((item) => item.id === value);
              changeScope({ projectId: value, aliases: (next?.repositories || []).map((repo) => repo.alias).filter((alias): alias is string => Boolean(alias)) }); }}
            options={projects.map((item) => ({ value: item.id, label: item.name }))} /></div>
          <div className="bm-field"><label>{t('benchRebuild.flow1Reference')}</label><Select showSearch optionFilterProp="label" value={draft.referenceFlow}
            onChange={(value) => changeScope({ referenceFlow: value })} options={flowOptions} /></div>
          <div className="bm-field"><label>{t('benchRebuild.flow2Challenger')}</label><Select showSearch optionFilterProp="label" value={draft.challengerFlow}
            onChange={(value) => update({ challengerFlow: value })} options={flowOptions} /></div>
          <div className="bm-field bm-span-2"><label>{t('benchRebuild.aliases')}</label><Select mode="multiple" value={draft.aliases}
            onChange={(value) => changeScope({ aliases: value })}
            options={aliases.map((alias) => ({ value: alias, label: alias }))} />
            <small>{t('benchRebuild.aliasHint')}</small></div>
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
        </div> : step === 3 ? <>
          <div className="bm-flow-grid">
            <div className="bm-field"><label>{t('benchRebuild.judgeName')}</label><Input value={draft.judgeName} onChange={(e) => update({ judgeName: e.target.value })} /></div>
            <div className="bm-field"><label>{t('benchRebuild.judgeModel')}</label><Input value={draft.judgeModel}
              onChange={(e) => update({ judgeModel: e.target.value })} placeholder={t('benchRebuild.modelId')} /></div>
          </div>
          <Tabs activeKey={judgeTab} onChange={setJudgeTab} items={[
            { key: 'instruction', label: t('benchRebuild.instruction') },
            { key: 'skills', label: t('benchRebuild.skillsSubagents') },
            { key: 'schema', label: t('benchRebuild.jsonSchema') },
          ]} />
          {judgeTab === 'instruction' ? <div className="bm-field"><label>{t('benchRebuild.judgeInstruction')}</label>
            <Input.TextArea rows={10} value={draft.judgeInstruction} onChange={(e) => update({ judgeInstruction: e.target.value })} /></div>
            : judgeTab === 'skills' ? <div className="bm-flow-grid">
              <div className="bm-field"><label>{t('nav.skills')}</label><Input value={draft.skills} onChange={(e) => update({ skills: e.target.value })} /></div>
              <div className="bm-field"><label>{t('nav.subagents')}</label><Input value={draft.subagents} onChange={(e) => update({ subagents: e.target.value })} /></div>
            </div> : <div className="bm-field"><label>{t('benchRebuild.jsonSchema')}</label><Input.TextArea rows={10} value={draft.schemaJson}
              onChange={(e) => update({ schemaJson: e.target.value })} placeholder={t('benchRebuild.coreSchemaHint')} /></div>}
          <Typography.Text type="secondary">{t('benchRebuild.judgeInputHint')}</Typography.Text>
        </> : step === 4 ? <div className="bm-review-grid">
          <Card title={t('benchRebuild.comparison')}><dl>
            <dt>{t('benchRebuild.referenceFlow')}</dt><dd>{draft.referenceFlow}</dd><dt>{t('benchRebuild.challengerFlow')}</dt><dd>{draft.challengerFlow}</dd>
            <dt>{t('benchRebuild.modeGates')}</dt><dd><BenchmarkBadge value={comparisonMode} /><BenchmarkBadge value={draft.gateMode} /></dd>
            <dt>{t('benchRebuild.aliases')}</dt><dd>{draft.aliases.join(', ')}</dd>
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
