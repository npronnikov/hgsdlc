import { useMemo } from 'react';
import { Alert, Button, Card, Checkbox, Empty, Input, Select, Space, Spin, Table, Tabs, Tooltip, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { MonacoEditor } from '@shared/ui/MonacoEditor';
import { configureMonacoThemes, getMonacoThemeName } from '@shared/lib/monacoTheme';
import { useThemeMode } from '@shared/theme/ThemeContext';
import { BenchmarkCandidateLaunchSettings } from './BenchmarkCandidateLaunchSettings';
import { HeaderActionsPortal } from '@app/shell';
import { useBenchmarkWizard } from '../hooks/useBenchmarkWizard';
import type { SourceRun } from '../model/benchmarkTypes';
import { BenchmarkBadge } from './BenchmarkShared';
import './benchmark.css';

const steps = ['flows', 'basket', 'gates', 'judge', 'review', 'results'] as const;

export function BenchmarkWizardPage(): JSX.Element {
  const { t, i18n } = useTranslation();
  const { isDark } = useThemeMode();
  const vm = useBenchmarkWizard();
  const dateLocale = i18n.resolvedLanguage?.startsWith('ru') ? 'ru-RU' : 'en-US';
  const {
    step, setStep, draft, update, judgeDefaults, projects, flowOptions, referenceFlowOptions, challengerIsDraft,
    aliases, requiredEnvVars, gateNodes, gateEnvVars, comparisonMode,
    models, modelsLoading, modelsError, setModelsReload, catalogLoading, catalogError, setCatalogReload,
    skillOptions, subagentOptions, basket, sources, busy, loading, error, setError, selected, canContinue,
    changeScope, toggleSource, save,
  } = vm;

  const baseSchemaJson = useMemo(() => {
    const schema = judgeDefaults?.schemaJson || '';
    try { return JSON.stringify(JSON.parse(schema), null, 2); } catch { return schema; }
  }, [judgeDefaults?.schemaJson]);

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
          <div className="bm-field"><label>{t('benchRebuild.project')}</label><Select aria-label={t('benchRebuild.project')} showSearch optionFilterProp="label"
            disabled={Boolean(draft.benchmarkId)}
            value={draft.projectId} onChange={(value) => { const next = projects.find((item) => item.id === value);
              changeScope({ projectId: value, aliases: (next?.repositories || []).map((repo) => repo.alias).filter((alias): alias is string => Boolean(alias)) }); }}
            options={projects.map((item) => ({ value: item.id, label: item.name }))} /></div>
          <div className="bm-field"><label>{t('benchRebuild.aliases')}</label><Select aria-label={t('benchRebuild.aliases')} mode="multiple" value={draft.aliases}
            onChange={(value) => changeScope({ aliases: value })}
            options={aliases.map((alias) => ({ value: alias, label: alias }))} />
            <small>{t('benchRebuild.aliasHint')}</small></div>
          <div className="bm-field"><label>{t('benchRebuild.flow1Reference')}</label><Select aria-label={t('benchRebuild.flow1Reference')} showSearch optionFilterProp="label" value={draft.referenceFlow}
            onChange={(value) => changeScope({ referenceFlow: value })} options={referenceFlowOptions} /></div>
          <div className="bm-field"><label>{t('benchRebuild.flow2Challenger')}{challengerIsDraft && <Tooltip title={t('benchRebuild.draftFlowWarning')}>
            <span role="img" aria-label={t('benchRebuild.draftFlowWarning')} style={{ marginLeft: 6, cursor: 'help' }}>ⓘ</span>
          </Tooltip>}</label><Select aria-label={t('benchRebuild.flow2Challenger')} showSearch optionFilterProp="label" value={draft.challengerFlow}
            onChange={(value) => update({ challengerFlow: value, runModel: '', env: {}, configuredEnvKeys: [], externalGateBindings: {} })} options={flowOptions} /></div>
          <BenchmarkCandidateLaunchSettings {...vm} />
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
          <Tabs defaultActiveKey="base" items={[
            { key: 'base', label: t('benchRebuild.baseJudgeTab'), children: <div className="bm-flow-grid bm-judge-columns">
              <div className="bm-field"><label htmlFor="benchmark-base-instruction">{t('benchRebuild.baseJudgeInstruction')}</label>
                <Input.TextArea id="benchmark-base-instruction" rows={18} readOnly value={judgeDefaults?.instruction || ''} /></div>
              <div className="bm-field"><label htmlFor="benchmark-base-schema">{t('benchRebuild.baseJudgeSchema')}</label>
                <Input.TextArea id="benchmark-base-schema" className="bm-schema-editor" rows={18} readOnly
                  value={baseSchemaJson} /></div>
            </div> },
            { key: 'additional', label: t('benchRebuild.additionalJudgeTab'), children: <>
              <p className="bm-muted">{t('benchRebuild.additionalJudgeHint')}</p>
              <div className="bm-flow-grid bm-judge-columns">
                <div className="bm-field"><label id="benchmark-additional-instruction-label">{t('benchRebuild.additionalJudgeInstruction')}</label>
                  <div className="bm-judge-editor" role="group" aria-labelledby="benchmark-additional-instruction-label">
                    <MonacoEditor height="400px" language="plaintext" value={draft.additionalInstruction}
                      beforeMount={configureMonacoThemes} theme={getMonacoThemeName(isDark)}
                      onChange={(value) => update({ additionalInstruction: value || '' })}
                      options={{ automaticLayout: true, minimap: { enabled: false }, wordWrap: 'on',
                        scrollBeyondLastLine: false, fontSize: 13, lineNumbers: 'off',
                        ariaLabel: t('benchRebuild.additionalJudgeInstruction'),
                        placeholder: t('benchRebuild.additionalInstructionHint') }} />
                  </div></div>
                <div className="bm-field"><label id="benchmark-additional-schema-label">{t('benchRebuild.additionalJudgeSchema')}</label>
                  <div className="bm-judge-editor" role="group" aria-labelledby="benchmark-additional-schema-label">
                    <MonacoEditor height="400px" language="json" value={draft.additionalSchemaJson}
                      beforeMount={configureMonacoThemes} theme={getMonacoThemeName(isDark)}
                      onChange={(value) => update({ additionalSchemaJson: value || '' })}
                      options={{ automaticLayout: true, minimap: { enabled: false }, wordWrap: 'on',
                        scrollBeyondLastLine: false, fontSize: 13, tabSize: 2, formatOnPaste: true,
                        ariaLabel: t('benchRebuild.additionalJudgeSchema'),
                        placeholder: t('benchRebuild.additionalSchemaHint') }} />
                  </div></div>
              </div>
            </> },
          ]} />
          <Typography.Text type="secondary">{t('benchRebuild.judgeInputHint')}</Typography.Text>
        </div> : step === 4 ? <div className="bm-review-grid">
          <Card title={t('benchRebuild.comparison')}><dl>
            <dt>{t('benchRebuild.referenceFlow')}</dt><dd>{draft.referenceFlow}</dd><dt>{t('benchRebuild.challengerFlow')}</dt><dd>{draft.challengerFlow}</dd>
            <dt>{t('benchRebuild.candidateRunModel')}</dt><dd>{draft.runModel}</dd>
            <dt>{t('benchRebuild.modeGates')}</dt><dd><BenchmarkBadge value={comparisonMode} /><BenchmarkBadge value={draft.gateMode} /></dd>
            <dt>{t('benchRebuild.aliases')}</dt><dd>{draft.aliases.join(', ')}</dd>
            {requiredEnvVars.length + gateEnvVars.length > 0 && <><dt>{t('runLaunch.envVarsTitle')}</dt>
              <dd>{[...requiredEnvVars, ...gateEnvVars].join(', ')}</dd></>}
            {gateNodes.length > 0 && <><dt>{t('runLaunch.externalGatesTitle')}</dt>
              <dd>{gateNodes.map((node) => `${node.node_id}: ${node.active_adapters.find((adapter) => adapter.id === draft.externalGateBindings[node.node_id])?.display_name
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
