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

interface ExternalGateSectionProps {
  nodes: ExternalGatePreflightNode[];
  loading: boolean;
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

export function ExternalGateSection({ nodes, loading }: ExternalGateSectionProps): JSX.Element | null {
  const { t } = useTranslation();
  if (nodes.length === 0) {
    return null;
  }
  const missing = nodes.filter((node) => node.status === 'missing');
  const choiceNodes = nodes.filter((node) => node.status === 'choice_required');
  const single = nodes.filter((node) => node.status === 'ok');

  return (
    <div className="run-launch-external-gates" data-testid={TESTIDS.runLaunch.externalGateSection}>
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
      {single.map((node) => (
        <div key={node.node_id} className="run-launch-external-gate-bound">
          {t('runLaunch.externalGateBound', {
            nodeId: node.node_id,
            adapter: node.active_adapters[0]?.display_name ?? node.adapter_type,
          })}
        </div>
      ))}
      {loading && <Spin size="small" />}
      {choiceNodes.map((node) => (
        <Form.Item
          key={node.node_id}
          className="run-launch-external-gate-choice"
          name={['external_gate_bindings', node.node_id]}
          label={t('runLaunch.externalGateChoose', { nodeId: node.node_id })}
        >
          <Select
            placeholder={t('runLaunch.externalGatePlaceholder')}
            options={node.active_adapters.map((adapter) => ({
              value: adapter.id,
              label: adapter.display_name,
            }))}
            data-testid={TESTIDS.runLaunch.externalGateSelect(node.node_id)}
          />
        </Form.Item>
      ))}
    </div>
  );
}
