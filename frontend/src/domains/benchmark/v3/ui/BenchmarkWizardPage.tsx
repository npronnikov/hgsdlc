import { Alert, Button, Card, Checkbox, Collapse, Empty, Input, Select, Space, Spin, Table, Tooltip, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import { useBenchmarkWizard } from '../hooks/useBenchmarkWizard';
import type { SourceRun } from '../model/benchmarkTypes';
import { BenchmarkBadge } from './BenchmarkShared';
import './benchmark.css';

const steps = ['flows', 'basket', 'gates', 'judge', 'review', 'results'] as const;

export function BenchmarkWizardPage(): JSX.Element {
  const { t, i18n } = useTranslation();
  const dateLocale = i18n.resolvedLanguage?.startsWith('ru') ? 'ru-RU' : 'en-US';
  const {
    step, setStep, draft, update, judgeDefaults, projects, flowOptions, referenceFlowOptions, challengerIsDraft,
    aliases, envLoading, envError, requiredEnvVars, envFlow, gateLoading, gateError, gateNodes, comparisonMode,
    models, modelsLoading, modelsError, setModelsReload, catalogLoading, catalogError, setCatalogReload,
    skillOptions, subagentOptions, basket, sources, busy, loading, error, setError, selected, canContinue,
    changeScope, toggleSource, save,
  } = useBenchmarkWizard();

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
