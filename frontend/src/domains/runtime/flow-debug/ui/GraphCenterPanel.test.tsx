import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen } from '@testing-library/react';
import { GraphCenterPanel } from './GraphCenterPanel';
import type { PolledRunLike as RunLike } from '@domains/runtime/run-detail';
import type { GraphCenterPanelProps } from './GraphCenterPanel';

// Keep-alive-проба: фактические монтирования панелей gate/code.
const keepAliveProbe = vi.hoisted(() => ({ humanGatePanelMounts: 0, consoleTabMounts: 0 }));

vi.mock('@domains/runtime/run-detail', async () => {
  const { useEffect, useState } = await import('react');
  return {
    HumanGatePanel: ({ runId, gateId }: { runId?: string | null; gateId?: string | null }) => {
      useEffect(() => {
        keepAliveProbe.humanGatePanelMounts += 1;
      }, []);
      // Локальный стейт как у useGateBuffer: keep-alive обязан сохранять его
      // между табами, а не только избегать ремоунта.
      const [draft, setDraft] = useState('');
      return (
        <div>
          <div>Human gate panel {String(gateId)}</div>
          <input
            aria-label="gate rework draft"
            value={draft}
            onChange={(event) => setDraft(event.target.value)}
          />
          <span data-testid="gate-run-id">{String(runId)}</span>
        </div>
      );
    },
    // ConsoleTab импортирует RunCodeEditor из того же модуля.
    RunCodeEditor: () => {
      useEffect(() => {
        keepAliveProbe.consoleTabMounts += 1;
      }, []);
      return <div>Run code editor</div>;
    },
  };
});

vi.mock('@domains/runtime/flow-graph', () => ({
  LiveGraph: () => <div>Live graph</div>,
}));

vi.mock('./DraftsTab', () => ({
  DraftsTab: () => <div>Drafts tab</div>,
}));

vi.mock('./RunDebugTab', () => ({
  RunDebugTab: () => <div>Run debug tab</div>,
}));

function buildRun(gateId: string | null): RunLike {
  return {
    run_id: 'run-1',
    status: 'waiting_gate',
    current_node_id: 'review',
    current_gate: gateId
      ? { gate_id: gateId, node_id: 'review', gate_kind: 'human_approval', status: 'awaiting_decision', payload: {} }
      : null,
    flow_snapshot: { nodes: [] },
    node_executions: [],
  } as unknown as RunLike;
}

function mountPanel(centerTab: GraphCenterPanelProps['centerTab']) {
  const baseProps: GraphCenterPanelProps = {
    graphPanelRef: { current: null },
    isGraphFullscreen: false,
    toggleGraphFullscreen: async () => {},
    onHideGraph: () => {},
    centerTab,
    setCenterTab: () => {},
    tabs: [{ key: 'graph', label: 'Graph' }, { key: 'code', label: 'Code' }, { key: 'gate', label: 'Gate' }],
    run: buildRun('gate-1'),
    nodeExecutions: [],
    isActive: false,
    selectedRunId: 'run-1',
    onNodeClick: () => {},
    onRefreshAfterGateResolve: async () => {},
    baseFlowId: undefined,
    draftVersion: undefined,
    draftContentKey: '0',
    monacoTheme: 'vs',
    onDraftSaved: () => {},
    onDraftDirtyChange: () => {},
  };
  const view = render(<GraphCenterPanel {...baseProps} />);
  return {
    rerender: (nextTab: GraphCenterPanelProps['centerTab'], gateId: string | null = 'gate-1') => {
      view.rerender(
        <GraphCenterPanel
          {...baseProps}
          centerTab={nextTab}
          run={buildRun(gateId)}
        />,
      );
    },
  };
}

describe('GraphCenterPanel gate/code keep-alive', () => {
  beforeEach(() => {
    keepAliveProbe.humanGatePanelMounts = 0;
    keepAliveProbe.consoleTabMounts = 0;
  });

  afterEach(() => {
    vi.clearAllMocks();
    document.body.innerHTML = '';
  });

  it('keeps the gate panel and its state alive across gate → code → gate switches', () => {
    const panel = mountPanel('gate');

    fireEvent.change(screen.getByLabelText('gate rework draft'), {
      target: { value: 'rework draft' },
    });

    panel.rerender('code');
    expect(screen.getByText('Run code editor')).toBeInTheDocument();

    panel.rerender('gate');

    expect(screen.getByText('Human gate panel gate-1')).toBeInTheDocument();
    expect(screen.getByLabelText('gate rework draft')).toHaveValue('rework draft');
    // Панели не размонтировались при смене таба — иначе гейт потерял бы rework-запросы.
    expect(keepAliveProbe.humanGatePanelMounts).toBe(1);
    expect(keepAliveProbe.consoleTabMounts).toBe(1);
  });

  it('remounts the gate panel when the gate changes', () => {
    const panel = mountPanel('gate');
    expect(screen.getByText('Human gate panel gate-1')).toBeInTheDocument();

    panel.rerender('gate', 'gate-2');

    // Новый gate_id — новый ключ панели: чистый ремоунт без стейта предыдущего гейта.
    expect(screen.getByText('Human gate panel gate-2')).toBeInTheDocument();
    expect(keepAliveProbe.humanGatePanelMounts).toBe(2);
  });
});
