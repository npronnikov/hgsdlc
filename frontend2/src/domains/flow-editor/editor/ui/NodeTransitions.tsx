/**
 * NodeTransitions — state-less секция NodeEditPanel: routing type + on_success /
 * on_rework (для ai dynamic), on_submit (human_input), on_approve/on_rework
 * (human_approval), AI custom dynamic handlers.
 *
 * Все данные/хендлеры из `editor`. Никаких hooks.
 * Из NodeEditPanel.jsx (lines 688-974).
 */

import { Button, Input, InputNumber, Select, Typography } from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';

import { DEFAULT_AI_ROUTING_TYPE, DEFAULT_REWORK } from '../../lib';
import type { UseFlowEditorResult } from '../hooks/useFlowEditor';

const { Title, Text } = Typography;

const SESSION_POLICY_OPTIONS = [
  { value: 'new_session', label: 'new_session' },
  { value: 'resume_previous_session', label: 'resume_previous_session' },
];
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
  const {
    selectedNode, selectedNodeKind,
    isReadOnly, nodeIdOptions, nodes,
    updateSelectedNode,
    removeSelectedNodeListItem,
  } = editor;

  if (selectedNodeKind === 'terminal') {
    return null;
  }

  const data = (selectedNode?.data ?? {}) as Record<string, unknown>;
  const aiRoutingType = selectedNodeKind === 'ai'
    ? (((data.routingType as string) || DEFAULT_AI_ROUTING_TYPE) === 'dynamic' ? 'dynamic' : 'static')
    : DEFAULT_AI_ROUTING_TYPE;
  const dynamicAiHandlers = selectedNodeKind === 'ai' && aiRoutingType === 'dynamic'
    ? ((data.customHandlers as Array<Record<string, unknown>>) || [])
    : [];

  const normalizeCustomHandlerName = (value: string): string => {
    const raw = String(value || '').trim().toLowerCase();
    if (!raw) {
      return '';
    }
    return raw.startsWith('on_') ? raw : `on_${raw}`;
  };
  const upsertAiCustomHandler = (index: number, updates: Record<string, unknown>): void => {
    const currentHandlers = Array.isArray(data.customHandlers)
      ? (data.customHandlers as Array<Record<string, unknown>>)
      : [];
    if (index < 0 || index >= currentHandlers.length) {
      return;
    }
    const nextHandlers = currentHandlers.map((handler, idx) => (idx === index ? { ...handler, ...updates } : handler));
    updateSelectedNode({ customHandlers: nextHandlers as never });
  };
  const addAiCustomHandler = (): void => {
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

  return (
    <div className="flow-section">
      <Title level={5}>Transitions</Title>
      {selectedNodeKind === 'ai' && (
        <div className="transition-block">
          <Text className="muted">Routing type</Text>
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
                  placeholder="Select node"
                  title="Transition node on success."
                  onChange={(value: string) => updateSelectedNode({ onSuccess: value || '' })}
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
                    placeholder="Select node"
                    title="Transition node when route=on_success."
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
                    placeholder="Select node"
                    title="Transition node when route=on_rework."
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
                    placeholder="max_loop_count (optional)"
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
              <Text type="secondary">Additional dynamic routes can be configured in the Dynamic handlers section.</Text>
            </>
          )}
        </>
      )}
      {selectedNodeKind === 'ai' && aiRoutingType === 'dynamic' && (
        <div className="transition-block">
          <Text className="muted">Dynamic handlers</Text>
          <Text type="secondary" style={{ display: 'block', marginTop: 4, marginBottom: 8 }}>
            Add custom `on_*` handlers used by route from step-summary.
          </Text>
          <div className="context-list">
            {dynamicAiHandlers.map((handler, index) => {
              const normalizedName = normalizeCustomHandlerName(String(handler?.name ?? ''));
              const isReserved = AI_CUSTOM_HANDLER_RESERVED_NAMES.has(normalizedName);
              return (
                <div key={`custom-handler-${index}`} className="context-row">
                  <div className="context-row-header">
                    <Text className="muted">Handler #{index + 1}</Text>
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
                      title="Custom route name, e.g. on_rework"
                      status={isReserved ? 'error' : ''}
                      onChange={(event) => upsertAiCustomHandler(index, { name: event.target.value })}
                      onBlur={(event) => {
                        const value = normalizeCustomHandlerName(event.target.value);
                        upsertAiCustomHandler(index, { name: value });
                      }}
                    />
                    {isReserved && (
                      <Text type="danger">System handler name is not allowed for dynamic routes.</Text>
                    )}
                    <Select
                      value={(handler?.transition as string) || undefined}
                      disabled={isReadOnly}
                      allowClear
                      options={nodeIdOptions}
                      placeholder="Select transition target"
                      onChange={(value: string) => upsertAiCustomHandler(index, { transition: value || '' })}
                    />
                    <InputNumber
                      min={1}
                      step={1}
                      precision={0}
                      value={(handler?.maxLoopCount as number | null) ?? null}
                      disabled={isReadOnly}
                      style={{ width: '100%' }}
                      placeholder="max_loop_count (optional)"
                      onChange={(value) => {
                        const normalized = Number.isInteger(value as number) && (value as number) > 0 ? (value as number) : null;
                        upsertAiCustomHandler(index, { maxLoopCount: normalized });
                      }}
                    />
                    {isAiTargetNode(handler?.transition) && (
                      <Select
                        value={(handler?.sessionPolicy as string) || undefined}
                        disabled={isReadOnly}
                        allowClear
                        options={SESSION_POLICY_OPTIONS}
                        placeholder="session_policy (optional)"
                        onChange={(value: string) => upsertAiCustomHandler(index, { sessionPolicy: value || '' })}
                      />
                    )}
                  </div>
                </div>
              );
            })}
            <Button
              type="default"
              icon={<PlusOutlined />}
              disabled={isReadOnly}
              onClick={addAiCustomHandler}
            >
              Add handler
            </Button>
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
                placeholder="Select node"
                title="Transition node after user input."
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
                placeholder="Select node"
                title="Transition node on rework."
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
                placeholder="Select node"
                title="Transition node after approve."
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
                placeholder="Select node"
                title="Transition node on rework."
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
              <Text type="secondary">Rework transition target for this gate.</Text>
            </div>
          </div>
        </>
      )}
    </div>
  );
}
