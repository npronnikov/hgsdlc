/**
 * ExternalGateSection — выбор адаптера внешнего гейта при запуске. Показывается
 * только если флоу содержит external_gate-узлы; выбор нужен при нескольких
 * ACTIVE-конфигурациях одного типа (late binding по префлайту).
 *
 * Селекты привязаны именованными Form.Item-путями ['external_gate_bindings', nodeId]:
 * значения попадают в form.validateFields() — ручной setFieldValue без имени поля
 * в payload запуска не попадает.
 */

import { Alert, Form, Select, Spin } from 'antd';
import { useTranslation } from 'react-i18next';

import { TESTIDS } from '@shared/testids/testids';
import type { ExternalGatePreflightNode } from '../hooks';
import { FieldHelp } from './FieldHelp';
import { ExternalGateEnvironmentFields } from '@shared/ui/ExternalGateEnvironmentFields';
import type { EnvField } from '@shared/lib/envVariables';

interface ExternalGateSectionProps {
  nodes: ExternalGatePreflightNode[];
  loading: boolean;
  existingEnvKeys?: string[];
  envFields?: EnvField[];
}

/**
 * Готовность к запуску: все external_gate-узлы либо ok (единственный адаптер),
 * либо choice_required с выбранным значением. missing или невыбранный выбор
 * должны блокировать кнопку запуска — как model-preflight блокирует своим ready.
 */
export function externalGateLaunchReady(
  nodes: ExternalGatePreflightNode[],
  bindings: Record<string, string> | undefined,
): boolean {
  return nodes.every(
    (node) =>
      (node.status === 'ok' && (!bindings?.[node.node_id] || node.active_adapters.some(
        (adapter) => adapter.id === bindings[node.node_id],
      ))) ||
      (node.status === 'choice_required' && node.active_adapters.some(
        (adapter) => adapter.id === bindings?.[node.node_id],
      )),
  );
}

export function availableExternalGateBindings(
  nodes: ExternalGatePreflightNode[], bindings: Record<string, string>,
): Record<string, string> {
  return Object.fromEntries(Object.entries(bindings).filter(([nodeId, adapterId]) =>
    nodes.some((node) => node.node_id === nodeId
      && node.active_adapters.some((adapter) => adapter.id === adapterId))));
}

export function ExternalGateSection({ nodes, loading, existingEnvKeys, envFields }: ExternalGateSectionProps): JSX.Element | null {
  const { t } = useTranslation();
  if (nodes.length === 0) {
    return null;
  }
  const missing = nodes.filter((node) => node.status === 'missing');
  const available = nodes.filter((node) => node.status !== 'missing');

  return (
    <div className="run-launch-external-gates" data-testid={TESTIDS.runLaunch.externalGateSection}>
      <div className="run-launch-field-heading">
        <h4 className="run-launch-external-gates-title run-launch-required-label">
          {t('runLaunch.externalGatesTitle')}
        </h4>
        <FieldHelp
          label={t('runLaunch.externalGatesHelpLabel')}
          description={t('runLaunch.externalGatesHelp')}
        />
      </div>
      {missing.map((node) => (
        <Alert
          key={node.node_id}
          type="error"
          showIcon
          style={{ marginBottom: 8 }}
          message={t('runLaunch.externalGateMissing', {
            nodeId: node.node_id,
            adapterType: node.adapter_type,
          })}
        />
      ))}
      {loading && <Spin size="small" />}
      {available.length > 0 && (
        <table className="run-launch-external-gate-table" aria-label={t('runLaunch.externalGatesTitle')}>
          <thead>
            <tr>
              <th scope="col">{t('runLaunch.externalGateNodeColumn')}</th>
              <th scope="col">{t('runLaunch.externalGateAdapterColumn')}</th>
            </tr>
          </thead>
          <tbody>
            {available.map((node) => (
              <tr key={node.node_id}>
                <td className="run-launch-external-gate-node">{node.node_id}</td>
                <td>
                  <Form.Item
                    className="run-launch-external-gate-choice"
                    name={node.status === 'choice_required' ? ['external_gate_bindings', node.node_id] : undefined}
                  >
                    <Select
                      aria-label={t('runLaunch.externalGateChoose', { nodeId: node.node_id })}
                      value={node.status === 'ok' ? node.active_adapters[0]?.id : undefined}
                      placeholder={t('runLaunch.externalGatePlaceholder')}
                      options={node.active_adapters.map((adapter) => ({
                        value: adapter.id,
                        label: adapter.display_name,
                      }))}
                      data-testid={TESTIDS.runLaunch.externalGateSelect(node.node_id)}
                    />
                  </Form.Item>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      {!loading && <ExternalGateEnvironmentFields nodes={nodes} existingKeys={existingEnvKeys} envFields={envFields} />}
    </div>
  );
}
