import { Alert, Input, Select, Spin, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { McpPreflightSection } from '@domains/runtime/run-launch';
import type { useBenchmarkWizard } from '../hooks/useBenchmarkWizard';
import { envVariableHint, envVariableLabel } from '@shared/lib/envVariables';

type Props = Pick<ReturnType<typeof useBenchmarkWizard>, 'draft' | 'update' | 'candidateNodes' | 'candidatePreflight'
  | 'envLoading' | 'envError' | 'envFlow' | 'requiredEnvVars' | 'envFields' | 'gateLoading' | 'gateError' | 'gateNodes'>;

export function BenchmarkCandidateLaunchSettings({ draft, update, candidateNodes, candidatePreflight,
  envLoading, envError, envFlow, requiredEnvVars, envFields, gateLoading, gateError, gateNodes }: Props): JSX.Element | null {
  const { t } = useTranslation();
  if (!draft.challengerFlow) return null;
  const { mcp, models } = candidatePreflight;
  const mcpRefs = candidateNodes.flatMap((node) => Array.isArray(node.mcp_refs)
    ? node.mcp_refs.filter((ref): ref is string => typeof ref === 'string')
      .map((ref) => ({ nodeId: String(node.id), ref })) : []);
  const envKeys = envFlow === draft.challengerFlow ? requiredEnvVars : [];
  const availableGates = gateNodes.filter((node) => node.status !== 'missing');

  return <section className="bm-span-2 bm-candidate-launch" aria-labelledby="benchmark-candidate-launch-title">
    <header>
      <h3 id="benchmark-candidate-launch-title">{t('benchRebuild.candidateLaunchTitle')}</h3>
      <p>{t('benchRebuild.candidateLaunchHint')}</p>
      <code>{draft.challengerFlow}</code>
    </header>
    {!draft.projectId ? <p className="bm-muted">{t('benchRebuild.selectProjectForPreflight')}</p> : <>
      <section className="bm-launch-section" aria-labelledby="benchmark-candidate-models">
        <h4 id="benchmark-candidate-models">{t('benchRebuild.candidateModels')}</h4>
        {models.loading && <Spin size="small" />}
        {models.error && <Alert type="error" showIcon message={t('runLaunch.modelsUnavailable')} description={models.error} />}
        {models.data && <>
          <div className="bm-field"><label htmlFor="benchmark-candidate-model">{t('benchRebuild.candidateRunModel')}</label>
            <Select id="benchmark-candidate-model" showSearch optionFilterProp="label"
              value={draft.runModel || undefined} onChange={(value) => update({ runModel: value })}
              options={models.data.available_models.map((model) => ({ value: model.model_id,
                label: model.name ? `${model.name} (${model.model_id})` : model.model_id,
                title: model.description || undefined }))} />
            <small>{t('benchRebuild.candidateModelsHint')}</small>
          </div>
          {models.data.unavailable_model_nodes.length > 0 && <Alert type="warning" showIcon
            message={t('benchRebuild.candidateModelReplacements')}
            description={models.data.unavailable_model_nodes.map((node) =>
              `${node.node_id}: ${node.configured_model} → ${draft.runModel || node.effective_model}`).join(', ')} />}
        </>}
      </section>
      <section className="bm-launch-section" aria-labelledby="benchmark-candidate-mcp">
        <h4 id="benchmark-candidate-mcp">{t('benchRebuild.candidateMcp')}</h4>
        <McpPreflightSection preflight={mcp} />
        {mcpRefs.length > 0 && <>
          <p className="bm-muted">{t('benchRebuild.candidateMcpHint')}</p>
          <table className="bm-gate-table"><thead><tr>
            <th scope="col">{t('runLaunch.externalGateNodeColumn')}</th><th scope="col">MCP ref</th>
          </tr></thead><tbody>{mcpRefs.map(({ nodeId, ref }) => <tr key={`${nodeId}/${ref}`}>
            <td><code>{nodeId}</code></td><td><code>{ref}</code>
              {mcp.ready && <Tag color="success">{t('benchRebuild.mcpAvailable')}</Tag>}</td>
          </tr>)}</tbody></table>
        </>}
        {mcp.ready && !envLoading && !envError && mcpRefs.length === 0 && <p className="bm-muted">{t('benchRebuild.noMcpRefs')}</p>}
      </section>
      <section className="bm-launch-section" aria-labelledby="benchmark-candidate-gates">
        <h4 id="benchmark-candidate-gates">{t('runLaunch.externalGatesTitle')}</h4>
        {gateLoading && <Spin size="small" />}
        {gateError && <Alert type="error" showIcon message={gateError} />}
        {!gateLoading && !gateError && gateNodes.length === 0 && <p className="bm-muted">{t('benchRebuild.noExternalGates')}</p>}
        {gateNodes.filter((node) => node.status === 'missing').map((node) =>
          <Alert key={node.node_id} type="error" showIcon message={t('runLaunch.externalGateMissing', {
            nodeId: node.node_id, adapterType: node.adapter_type })} />)}
        {availableGates.length > 0 && <table className="bm-gate-table">
          <thead><tr><th scope="col">{t('runLaunch.externalGateNodeColumn')}</th>
            <th scope="col">{t('runLaunch.externalGateAdapterColumn')}</th></tr></thead>
          <tbody>{availableGates.map((node) => <tr key={node.node_id}>
            <td><code>{node.node_id}</code><small>{node.adapter_type}</small></td>
            <td><Select aria-label={t('runLaunch.externalGateChoose', { nodeId: node.node_id })}
              value={draft.externalGateBindings[node.node_id] || (node.status === 'ok' ? node.active_adapters[0]?.id : undefined)}
              placeholder={t('runLaunch.externalGatePlaceholder')}
              onChange={(value) => update({ externalGateBindings: { ...draft.externalGateBindings, [node.node_id]: value } })}
              options={node.active_adapters.map((adapter) => ({ value: adapter.id, label: adapter.display_name }))} /></td>
          </tr>)}</tbody>
        </table>}
      </section>
      <section className="bm-launch-section" aria-labelledby="benchmark-candidate-env">
        <h4 id="benchmark-candidate-env">{t('runLaunch.envVarsTitle')}</h4>
        {envLoading && <Spin size="small" />}
        {envError && <Alert type="error" showIcon message={envError} />}
        {!envLoading && !envError && envKeys.length === 0 && <p className="bm-muted">{t('benchRebuild.noCandidateEnv')}</p>}
        <div className="bm-flow-grid">{envKeys.map((key) => <div className="bm-field" key={key}>
          <label htmlFor={`benchmark-env-${key}`}>{envVariableLabel(envFields, key)}</label>
          <Input id={`benchmark-env-${key}`} value={draft.env[key] || ''}
            aria-required
            placeholder={draft.configuredEnvKeys.includes(key) ? t('benchRebuild.envAlreadySet') : envVariableHint(envFields, key)}
            onChange={(event) => update({ env: { ...draft.env, [key]: event.target.value },
              configuredEnvKeys: event.target.value.trim() ? draft.configuredEnvKeys
                : draft.configuredEnvKeys.filter((configured) => configured !== key) })} />
        </div>)}</div>
      </section>
    </>}
  </section>;
}
