/**
 * NodeTransitions — state-less секция NodeEditPanel: routing type + on_success /
 * on_rework (ai dynamic и command), on_submit (human_input), on_approve/on_rework
 * (human_approval), custom on_* handlers (ai dynamic routing и command-ноды —
 * runtime команд диспетчеризует переходы по route из step-summary; у гейтов —
 * только отображение/правка существующих серверных конфигов без создания новых).
 *
 * Данные узла/хендлеры из `editor`; типы внешних провайдеров — из backend.
 * Из NodeEditPanel.jsx (lines 688-974).
 */

import { Button, Input, InputNumber, Select, Typography } from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useExternalGateProviders } from '@shared/index';

import { DEFAULT_AI_ROUTING_TYPE, DEFAULT_REWORK } from '../../lib';
import type { UseFlowEditorResult } from '../hooks/useFlowEditor';

const { Title, Text } = Typography;

const SESSION_POLICY_OPTIONS = [
  { value: 'new_session', label: 'new_session' },
  { value: 'resume_previous_session', label: 'resume_previous_session' },
];
const KEEP_CHANGES_OPTIONS = [
  { value: true, label: 'true' },
  { value: false, label: 'false' },
];
type ReworkData = {
  transition?: string;
  maxLoopCount?: number | null;
  keepChanges?: boolean | null;
  sessionPolicy?: string;
};
const AI_CUSTOM_HANDLER_RESERVED_NAMES = new Set([
  'on_success',
  'on_failure',
  'on_submit',
  'on_approve',
  'on_rework',
]);

export interface NodeTransitionsProps {
  editor: UseFlowEditorResult;
}

export function NodeTransitions({ editor }: NodeTransitionsProps): JSX.Element | null {
  const { t } = useTranslation();
  const {
    selectedNode, selectedNodeKind,
    isReadOnly, nodeIdOptions, nodes,
    updateSelectedNode,
    removeSelectedNodeListItem,
  } = editor;
  const isExternalGateKind = selectedNodeKind === 'external_gate';
  const providerCatalog = useExternalGateProviders(isExternalGateKind);

  if (selectedNodeKind === 'terminal') {
    return null;
  }

  const data = (selectedNode?.data ?? {}) as Record<string, unknown>;
  const aiRoutingType = selectedNodeKind === 'ai'
    ? (((data.routingType as string) || DEFAULT_AI_ROUTING_TYPE) === 'dynamic' ? 'dynamic' : 'static')
    : DEFAULT_AI_ROUTING_TYPE;
  const isGateKind = selectedNodeKind === 'human_input' || selectedNodeKind === 'human_approval';
  const nodeCustomHandlers = (data.customHandlers as Array<Record<string, unknown>>) || [];
  // Custom on_* handlers are editable for ai-dynamic routing and for command nodes
  // (the runtime dispatches command transitions by route name from step-summary).
  // Gate custom handlers are server-side YAML config the gate runtime does not
  // dispatch (only on_submit/on_approve/on_rework): show them solely so a removed
  // custom edge stays recoverable — creating new dead configs is not offered.
  const showCustomHandlers = selectedNodeKind === 'command'
    || (selectedNodeKind === 'ai' && aiRoutingType === 'dynamic')
    || (isGateKind && nodeCustomHandlers.length > 0);
  const canAddCustomHandler = !isGateKind;
  const customHandlers = showCustomHandlers ? nodeCustomHandlers : [];
  const onRework = ((data.onRework as ReworkData | undefined) || DEFAULT_REWORK);
  const updateRework = (updates: ReworkData): void => {
    updateSelectedNode({ onRework: { ...onRework, ...updates } } as never);
  };

  const normalizeCustomHandlerName = (value: string): string => {
    const raw = String(value || '').trim().toLowerCase();
    if (!raw) {
      return '';
    }
    return raw.startsWith('on_') ? raw : `on_${raw}`;
  };
  const upsertCustomHandler = (index: number, updates: Record<string, unknown>): void => {
    const currentHandlers = Array.isArray(data.customHandlers)
      ? (data.customHandlers as Array<Record<string, unknown>>)
      : [];
    if (index < 0 || index >= currentHandlers.length) {
      return;
    }
    const nextHandlers = currentHandlers.map((handler, idx) => (idx === index ? { ...handler, ...updates } : handler));
    updateSelectedNode({ customHandlers: nextHandlers as never });
  };
  const addCustomHandler = (): void => {
    const currentHandlers = Array.isArray(data.customHandlers)
      ? (data.customHandlers as Array<Record<string, unknown>>)
      : [];
    let suffix = currentHandlers.length + 1;
    let candidate = `on_route_${suffix}`;
    const used = new Set(currentHandlers.map((handler) => String(handler?.name || '').trim()));
    while (used.has(candidate) || AI_CUSTOM_HANDLER_RESERVED_NAMES.has(candidate)) {
      suffix += 1;
      candidate = `on_route_${suffix}`;
    }
    updateSelectedNode({
      customHandlers: [
        ...currentHandlers,
        { name: candidate, transition: '', maxLoopCount: null, sessionPolicy: '' },
      ] as never,
    });
  };
  const isAiTargetNode = (nodeId: unknown): boolean => {
    if (!nodeId) {
      return false;
    }
    const targetNode = Array.isArray(nodes) ? nodes.find((node) => node?.id === nodeId) : null;
    const targetKind = targetNode?.data?.nodeKind || targetNode?.data?.type;
    return targetKind === 'ai';
  };
  // external_gate: ровно три маршрута; on_rework обязан вернуть ран к ai/command-узлу,
  // on_timeout живёт в customHandlers (это «нестандартное» on_*-имя для сериализатора)
  const onTimeoutHandler = ((data.customHandlers as Array<Record<string, unknown>>) || [])
    .find((handler) => String(handler?.name || '') === 'on_timeout');
  const updateOnTimeout = (transition: string): void => {
    const others = ((data.customHandlers as Array<Record<string, unknown>>) || [])
      .filter((handler) => String(handler?.name || '') !== 'on_timeout');
    updateSelectedNode({
      customHandlers: transition
        ? [...others, { name: 'on_timeout', transition, maxLoopCount: null, sessionPolicy: '' }]
        : others,
    } as never);
  };

  return (
    <div className="flow-section">
      <Title level={5}>{t('flowEditor.titleTransitions')}</Title>
      {isExternalGateKind && (
        <>
          <div className="transition-block">
            <Text className="muted">{t('flowEditor.labelAdapterType')}</Text>
            <div className="field-control">
              <Select
                value={(data.adapterType as string) || undefined}
                disabled={isReadOnly || providerCatalog.loading || !!providerCatalog.error || !providerCatalog.providers.length}
                loading={providerCatalog.loading}
                options={providerCatalog.providers.map(provider => ({ value: provider.type, label: provider.display_name }))}
                placeholder={t('flowEditor.phAdapterType')}
                onChange={(value: string) => updateSelectedNode({ adapterType: value || '' } as never)}
              />
            </div>
            {providerCatalog.error && <Text type="danger">{t('common.externalGateProvidersLoadError')}</Text>}
            <Text type="secondary" style={{ display: 'block', marginTop: 4 }}>
              {t('flowEditor.hintAdapterLateBinding')}
            </Text>
          </div>
          <div className="transition-block">
            <Text className="muted mono">on_success</Text>
            <div className="field-control">
              <Select
                value={(data.onSuccess as string) || undefined}
                disabled={isReadOnly}
                allowClear
                options={nodeIdOptions}
                placeholder={t('flowEditor.phSelectNode')}
                onChange={(value: string) => updateSelectedNode({ onSuccess: value || '' })}
              />
            </div>
          </div>
          <div className="transition-block">
            <Text className="muted mono">on_rework</Text>
            <div className="field-control">
              <Select
                value={onRework.transition || undefined}
                disabled={isReadOnly}
                allowClear
                options={nodeIdOptions}
                placeholder={t('flowEditor.phSelectNode')}
                title={t('flowEditor.tipOnReworkExternalGate')}
                onChange={(value: string) => updateRework({ transition: value || '' })}
              />
            </div>
            <div className="field-control" style={{ marginTop: 8 }}>
              <InputNumber
                min={1}
                precision={0}
                value={onRework.maxLoopCount ?? null}
                disabled={isReadOnly}
                style={{ width: '100%' }}
                placeholder={t('flowEditor.phMaxLoopCount')}
                onChange={(value) => {
                  const normalized = Number.isInteger(value as number) && (value as number) > 0 ? (value as number) : null;
                  updateRework({ maxLoopCount: normalized });
                }}
              />
            </div>
            <div className="field-control" style={{ marginTop: 8 }}>
              <Select
                value={onRework.keepChanges ?? undefined}
                disabled={isReadOnly}
                allowClear
                options={KEEP_CHANGES_OPTIONS}
                placeholder={t('flowEditor.phKeepChanges')}
                onChange={(value: boolean | undefined) => {
                  updateRework({ keepChanges: typeof value === 'boolean' ? value : null });
                }}
              />
            </div>
            <div className="field-control" style={{ marginTop: 8 }}>
              <Select
                value={onRework.sessionPolicy || undefined}
                disabled={isReadOnly}
                allowClear
                options={SESSION_POLICY_OPTIONS}
                placeholder={t('flowEditor.phSessionPolicy')}
                onChange={(value: string) => updateRework({ sessionPolicy: value || '' })}
              />
            </div>
          </div>
          <div className="transition-block">
            <Text className="muted mono">on_timeout</Text>
            <div className="field-control">
              <Select
                value={(onTimeoutHandler?.transition as string) || undefined}
                disabled={isReadOnly}
                allowClear
                options={nodeIdOptions}
                placeholder={t('flowEditor.phSelectNode')}
                onChange={(value: string) => updateOnTimeout(value || '')}
              />
            </div>
          </div>
        </>
      )}
      {selectedNodeKind === 'ai' && (
        <div className="transition-block">
          <Text className="muted">{t('flowEditor.labelRoutingType')}</Text>
          <div className="field-control">
            <Select
              value={aiRoutingType}
              disabled={isReadOnly}
              options={[
                { value: 'static', label: 'static' },
                { value: 'dynamic', label: 'dynamic' },
              ]}
              onChange={(value: string) => {
                if (value === 'dynamic') {
                  updateSelectedNode({
                    routingType: 'dynamic',
                    customHandlers: (Array.isArray(data.customHandlers)
                      ? (data.customHandlers as Array<Record<string, unknown>>)
                      : []) as never,
                  });
                  return;
                }
                updateSelectedNode({
                  routingType: 'static',
                  onSuccess: (data.onSuccess as string) || '',
                });
              }}
            />
          </div>
        </div>
      )}
      {(selectedNodeKind === 'ai' || selectedNodeKind === 'command') && (
        <>
          {(selectedNodeKind === 'command' || aiRoutingType === 'static') && (
            <div className="transition-block">
              <Text className="muted mono">on_success</Text>
              <div className="field-control">
                <Select
                  value={(data.onSuccess as string) || undefined}
                  disabled={isReadOnly}
                  allowClear
                  options={nodeIdOptions}
                  placeholder={t('flowEditor.phSelectNode')}
                  title={t('flowEditor.tipOnSuccessStatic')}
                  onChange={(value: string) => updateSelectedNode({ onSuccess: value || '' })}
                />
              </div>
            </div>
          )}
          {selectedNodeKind === 'command' && (
            <div className="transition-block">
              <Text className="muted mono">on_rework</Text>
              <div className="field-control">
                <Select
                  value={onRework.transition || undefined}
                  disabled={isReadOnly}
                  allowClear
                  options={nodeIdOptions}
                  placeholder={t('flowEditor.phSelectNode')}
                  title={t('flowEditor.tipOnReworkDynamic')}
                  onChange={(value: string) => updateRework({ transition: value || '' })}
                />
              </div>
              <div className="field-control" style={{ marginTop: 8 }}>
                <InputNumber
                  min={1}
                  precision={0}
                  value={onRework.maxLoopCount ?? null}
                  disabled={isReadOnly}
                  style={{ width: '100%' }}
                  placeholder={t('flowEditor.phMaxLoopCount')}
                  onChange={(value) => {
                    const normalized = Number.isInteger(value as number) && (value as number) > 0 ? (value as number) : null;
                    updateRework({ maxLoopCount: normalized });
                  }}
                />
              </div>
              {/* Валидатор требует явных keep_changes/session_policy у command/ai on_rework. */}
              <div className="field-control" style={{ marginTop: 8 }}>
                <Select
                  value={onRework.keepChanges ?? undefined}
                  disabled={isReadOnly}
                  allowClear
                  options={KEEP_CHANGES_OPTIONS}
                  placeholder={t('flowEditor.phKeepChanges')}
                  onChange={(value: boolean | undefined) => {
                    updateRework({ keepChanges: typeof value === 'boolean' ? value : null });
                  }}
                />
              </div>
              <div className="field-control" style={{ marginTop: 8 }}>
                <Select
                  value={onRework.sessionPolicy || undefined}
                  disabled={isReadOnly}
                  allowClear
                  options={SESSION_POLICY_OPTIONS}
                  placeholder={t('flowEditor.phSessionPolicy')}
                  onChange={(value: string) => updateRework({ sessionPolicy: value || '' })}
                />
              </div>
            </div>
          )}
          {selectedNodeKind === 'ai' && aiRoutingType === 'dynamic' && (
            <>
              <div className="transition-block">
                <Text className="muted mono">on_success</Text>
                <div className="field-control">
                  <Select
                    value={(data.onSuccess as string) || undefined}
                    disabled={isReadOnly}
                    allowClear
                    options={nodeIdOptions}
                    placeholder={t('flowEditor.phSelectNode')}
                    title={t('flowEditor.tipOnSuccessDynamic')}
                    onChange={(value: string) => updateSelectedNode({ onSuccess: value || '' })}
                  />
                </div>
              </div>
              <div className="transition-block">
                <Text className="muted mono">on_rework</Text>
                <div className="field-control">
                  <Select
                    value={((data.onRework as { transition?: string } | undefined) || DEFAULT_REWORK).transition || undefined}
                    disabled={isReadOnly}
                    allowClear
                    options={nodeIdOptions}
                    placeholder={t('flowEditor.phSelectNode')}
                    title={t('flowEditor.tipOnReworkDynamic')}
                    onChange={(value: string) => {
                      const current = (data.onRework as { transition?: string; maxLoopCount?: number | null; keepChanges?: boolean | null; sessionPolicy?: string } | undefined) || DEFAULT_REWORK;
                      updateSelectedNode({
                        onRework: {
                          ...current,
                          transition: value || '',
                        } as never,
                      });
                    }}
                  />
                </div>
                <div className="field-control" style={{ marginTop: 8 }}>
                  <InputNumber
                    min={1}
                    precision={0}
                    value={((data.onRework as { maxLoopCount?: number | null } | undefined) || DEFAULT_REWORK).maxLoopCount ?? null}
                    disabled={isReadOnly}
                    style={{ width: '100%' }}
                    placeholder={t('flowEditor.phMaxLoopCount')}
                    onChange={(value) => {
                      const normalized = Number.isInteger(value as number) && (value as number) > 0 ? (value as number) : null;
                      const current = (data.onRework as { transition?: string; maxLoopCount?: number | null; keepChanges?: boolean | null; sessionPolicy?: string } | undefined) || DEFAULT_REWORK;
                      updateSelectedNode({
                        onRework: {
                          ...current,
                          maxLoopCount: normalized,
                        } as never,
                      });
                    }}
                  />
                </div>
              </div>
              <Text type="secondary">{t('flowEditor.hintDynamicRoutes')}</Text>
            </>
          )}
        </>
      )}
      {showCustomHandlers && (
        <div className="transition-block">
          <Text className="muted">
            {selectedNodeKind === 'ai' && aiRoutingType === 'dynamic'
              ? t('flowEditor.labelDynamicHandlers')
              : t('flowEditor.labelCustomHandlers')}
          </Text>
          <Text type="secondary" style={{ display: 'block', marginTop: 4, marginBottom: 8 }}>
            {isGateKind
              ? t('flowEditor.hintGateCustomHandlers')
              : t('flowEditor.hintCustomHandlers')}
          </Text>
          <div className="context-list">
            {customHandlers.map((handler, index) => {
              const normalizedName = normalizeCustomHandlerName(String(handler?.name ?? ''));
              const isReserved = AI_CUSTOM_HANDLER_RESERVED_NAMES.has(normalizedName);
              return (
                <div key={`custom-handler-${index}`} className="context-row">
                  <div className="context-row-header">
                    <Text className="muted">{t('flowEditor.labelHandlerN', { n: index + 1 })}</Text>
                    <Button
                      size="small"
                      type="default"
                      danger
                      className="artifact-delete-btn"
                      icon={<DeleteOutlined />}
                      disabled={isReadOnly}
                      onClick={() => removeSelectedNodeListItem('customHandlers', index)}
                    />
                  </div>
                  <div className="context-row-fields">
                    <Input
                      value={(handler?.name as string) || ''}
                      disabled={isReadOnly}
                      placeholder="on_rework"
                      title={t('flowEditor.tipHandlerName')}
                      status={isReserved ? 'error' : ''}
                      onChange={(event) => upsertCustomHandler(index, { name: event.target.value })}
                      onBlur={(event) => {
                        const value = normalizeCustomHandlerName(event.target.value);
                        upsertCustomHandler(index, { name: value });
                      }}
                    />
                    {isReserved && (
                      <Text type="danger">{t('flowEditor.errReservedHandler')}</Text>
                    )}
                    <Select
                      value={(handler?.transition as string) || undefined}
                      disabled={isReadOnly}
                      allowClear
                      options={nodeIdOptions}
                      placeholder={t('flowEditor.phSelectTransitionTarget')}
                      onChange={(value: string) => upsertCustomHandler(index, { transition: value || '' })}
                    />
                    <InputNumber
                      min={1}
                      step={1}
                      precision={0}
                      value={(handler?.maxLoopCount as number | null) ?? null}
                      disabled={isReadOnly}
                      style={{ width: '100%' }}
                      placeholder={t('flowEditor.phMaxLoopCount')}
                      onChange={(value) => {
                        const normalized = Number.isInteger(value as number) && (value as number) > 0 ? (value as number) : null;
                        upsertCustomHandler(index, { maxLoopCount: normalized });
                      }}
                    />
                    {isAiTargetNode(handler?.transition) && (
                      <Select
                        value={(handler?.sessionPolicy as string) || undefined}
                        disabled={isReadOnly}
                        allowClear
                        options={SESSION_POLICY_OPTIONS}
                        placeholder={t('flowEditor.phSessionPolicy')}
                        onChange={(value: string) => upsertCustomHandler(index, { sessionPolicy: value || '' })}
                      />
                    )}
                  </div>
                </div>
              );
            })}
            {canAddCustomHandler && (
              <Button
                type="default"
                icon={<PlusOutlined />}
                disabled={isReadOnly}
                onClick={addCustomHandler}
              >
                {t('flowEditor.btnAddHandler')}
              </Button>
            )}
          </div>
        </div>
      )}
      {selectedNodeKind === 'human_input' && (
        <>
          <div className="transition-block">
            <Text className="muted mono">on_submit</Text>
            <div className="field-control">
              <Select
                value={(data.onSubmit as string) || undefined}
                disabled={isReadOnly}
                allowClear
                options={nodeIdOptions}
                placeholder={t('flowEditor.phSelectNode')}
                title={t('flowEditor.tipOnSubmit')}
                onChange={(value: string) => updateSelectedNode({ onSubmit: value || '' })}
              />
            </div>
          </div>
          <div className="transition-block">
            <Text className="muted mono">on_rework</Text>
            <div className="field-control">
              <Select
                value={((data.onRework as { transition?: string } | undefined) || DEFAULT_REWORK).transition || undefined}
                disabled={isReadOnly}
                allowClear
                options={nodeIdOptions}
                placeholder={t('flowEditor.phSelectNode')}
                title={t('flowEditor.tipOnReworkHumanInput')}
                onChange={(value: string) => {
                  const current = (data.onRework as { transition?: string; maxLoopCount?: number | null; keepChanges?: boolean | null; sessionPolicy?: string } | undefined) || DEFAULT_REWORK;
                  updateSelectedNode({
                    onRework: {
                      ...current,
                      transition: value || '',
                    } as never,
                  });
                }}
              />
            </div>
          </div>
        </>
      )}
      {selectedNodeKind === 'human_approval' && (
        <>
          <div className="transition-block">
            <Text className="muted mono">on_approve</Text>
            <div className="field-control">
              <Select
                value={(data.onApprove as string) || undefined}
                disabled={isReadOnly}
                allowClear
                options={nodeIdOptions}
                placeholder={t('flowEditor.phSelectNode')}
                title={t('flowEditor.tipOnApprove')}
                onChange={(value: string) => updateSelectedNode({ onApprove: value || '' })}
              />
            </div>
          </div>
          <div className="transition-block">
            <Text className="muted mono">on_rework</Text>
            <div className="field-control">
              <Select
                value={((data.onRework as { transition?: string } | undefined) || DEFAULT_REWORK).transition || undefined}
                disabled={isReadOnly}
                allowClear
                options={nodeIdOptions}
                placeholder={t('flowEditor.phSelectNode')}
                title={t('flowEditor.tipOnReworkHumanInput')}
                onChange={(value: string) => {
                  const current = (data.onRework as { transition?: string; maxLoopCount?: number | null; keepChanges?: boolean | null; sessionPolicy?: string } | undefined) || DEFAULT_REWORK;
                  updateSelectedNode({
                    onRework: {
                      ...current,
                      transition: value || '',
                    } as never,
                  });
                }}
              />
            </div>
            <div
              className="field-control"
              style={{ marginTop: 8, display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12 }}
            >
              <Text type="secondary">{t('flowEditor.tipOnReworkGate')}</Text>
            </div>
          </div>
        </>
      )}
    </div>
  );
}
