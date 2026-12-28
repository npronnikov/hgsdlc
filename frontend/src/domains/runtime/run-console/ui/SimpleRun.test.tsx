import { describe, expect, it, vi } from 'vitest';
import { act, fireEvent, render, screen } from '@testing-library/react';
import { MemoryRouter } from 'react-router-dom';
import type { RunLike } from '@domains/runtime/run-detail';
import { ThemeModeProvider } from '@shared/index';
import { readSnapshot } from '../api/simpleRunApi';
import { SimpleRun } from './SimpleRun';

vi.mock('../api/simpleRunApi', () => ({ readSnapshot: vi.fn() }));

vi.mock('@domains/runtime/run-detail', async importOriginal => ({
  ...await importOriginal<typeof import('@domains/runtime/run-detail')>(),
  usePrStates: () => ({ prStates: [{ alias: 'service', pr_number: 14, pr_url: '/pull/14', merged: true, closed: true }] }),
}));

type SimpleProps = React.ComponentProps<typeof SimpleRun>;

function view(status: string, patch: RunLike = {}, diagnosis?: SimpleProps['diagnosis'], gateVisible = false, nodes: SimpleProps['nodes'] = [], canOperate = true) {
  const run = { run_id: 'private-id', feature_request: 'Generate CSV', flow_canonical_name: 'csv-flow',
    worker_id: 'private-worker', model_resolution: { selected_model: 'private-model' },
    current_gate: status === 'waiting_gate' ? { gate_id: 'first' } : null,
    status, ...patch };
  return <MemoryRouter><SimpleRun active canOperate={canOperate} run={run} project="Order service" nodes={nodes}
    gate={!!run.current_gate} gateVisible={gateVisible} toggleGate={vi.fn()} attach={vi.fn()} code={false} toggleCode={vi.fn()} onAction={vi.fn()}
    diagnosis={diagnosis} /></MemoryRouter>;
}

describe('Simple run summary', () => {
  it('offers one inline review action and full screen only after opening an accessible approval', () => {
    const approval = (can_open: boolean, expanded = false) => view('waiting_gate', {
      current_gate: { gate_id: 'gate', gate_kind: 'human_approval', can_open },
    }, undefined, expanded);
    const { rerender } = render(approval(true));
    expect(screen.getByRole('button', { name: 'Open review materials' })).toHaveAttribute('aria-expanded', 'false');
    expect(screen.queryByRole('link', { name: /open review/i })).not.toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Open Gate' })).not.toBeInTheDocument();
    expect(screen.queryByTestId('simple-fullscreen')).toBeNull();
    rerender(approval(true, true));
    expect(screen.getByRole('button', { name: 'Collapse Gate' })).toHaveAttribute('aria-expanded', 'true');
    fireEvent.click(screen.getByRole('button', { name: 'Full screen' }));
    expect(screen.getByRole('button', { name: 'Exit full screen' })).toBeVisible();
    fireEvent.keyDown(window, { key: 'Escape' });
    expect(screen.getByRole('button', { name: 'Collapse Gate' })).toBeVisible();
    rerender(approval(false));
    expect(screen.queryByTestId('simple-toggle-gate')).toBeNull();
  });

  it.each(['human_input', 'ai_clarification'] as const)('keeps the Open Gate action for %s', gate_kind => {
    render(view('waiting_gate', { current_gate: { gate_id: 'gate', gate_kind, can_open: true } }));
    expect(screen.getByRole('button', { name: 'Open Gate' })).toBeVisible();
    expect(screen.queryByText('Open review materials')).toBeNull();
  });

  it('keeps the last five checkmarks in order and preserves the expanded choice as the run advances', () => {
    const steps = (count: number, status = 'running', gateVisible = false) => view(status, {}, undefined, gateVisible, [
      { node_id: 'old', status: 'succeeded', current_line: false },
      { node_id: 'failed', status: 'failed' },
      { node_id: 'a', status: 'succeeded', step_summary_json: { actions: ['One', 'Two'] } },
      ...['Three', 'Four', 'Five', 'Six', 'Seven', 'Eight'].slice(0, count - 2)
        .map(node_id => ({ node_id, status: 'succeeded' })),
      { node_id: 'done', status: 'succeeded', node_kind: 'terminal' },
    ]);
    const { rerender } = render(steps(5));
    const visible = () => screen.getAllByRole('listitem').map(item => item.textContent);
    expect(visible()).toEqual(['One', 'Two', 'Three', 'Four', 'Five']);
    expect(screen.queryByTestId('simple-toggle-steps')).toBeNull();
    rerender(steps(6));
    expect(visible()).toEqual(['Two', 'Three', 'Four', 'Five', 'Six']);
    expect(screen.getByRole('button', { name: 'Show earlier steps (1)' })).toHaveAttribute('aria-expanded', 'false');
    rerender(steps(7, 'waiting_gate'));
    expect(visible()).toEqual(['Three', 'Four', 'Five', 'Six', 'Seven']);
    fireEvent.click(screen.getByRole('button', { name: 'Show earlier steps (2)' }));
    expect(visible()).toEqual(['One', 'Two', 'Three', 'Four', 'Five', 'Six', 'Seven']);
    rerender(steps(7, 'waiting_gate', true));
    expect(screen.queryByTestId('simple-done')).toBeNull();
    rerender(steps(8, 'waiting_publish'));
    expect(screen.getByTestId('simple-toggle-steps')).toHaveAttribute('aria-expanded', 'true');
    expect(visible()).toEqual(['One', 'Two', 'Three', 'Four', 'Five', 'Six', 'Seven', 'Eight']);
    fireEvent.click(screen.getByRole('button', { name: 'Collapse list' }));
    rerender(steps(8, 'completed'));
    expect(visible()).toEqual(['Four', 'Five', 'Six', 'Seven', 'Eight']);
  });

  it('starts agent logs collapsed for a product owner and lets them reveal the output', async () => {
    vi.mocked(readSnapshot).mockResolvedValue({ content: 'Agent output', lines: 1, offset: 12, running: false });
    const step = (kind: string) => <ThemeModeProvider>
      {view('running', { current_node_id: kind }, undefined, false, [
        { node_execution_id: kind, node_id: kind, node_kind: kind, status: 'running', attempt_no: 1 },
      ], false)}
    </ThemeModeProvider>;
    const { rerender } = render(step('ai'));
    expect(await screen.findByText('Log lines · 1')).toBeVisible();
    expect(screen.queryByTestId('simple-line')).toBeNull();
    rerender(step('command'));
    expect(await screen.findByText('Agent output')).toBeVisible();
    rerender(step('ai'));
    expect(screen.queryByTestId('simple-line')).toBeNull();
    fireEvent.click(screen.getByTestId('simple-tail'));
    expect(await screen.findByText('Agent output')).toBeVisible();
  });

  it('keeps the log collapsed across attempts and only shows the new output on reopening', async () => {
    const step = (id: string, kind: string) => <ThemeModeProvider>
      {view('running', { current_node_id: id }, undefined, false, [
        { node_execution_id: id, node_id: id, node_kind: kind, status: 'running', attempt_no: 1 },
      ])}
    </ThemeModeProvider>;
    vi.mocked(readSnapshot).mockImplementation(async (_, attempt) => ({
      content: 'output-' + attempt, lines: 1, offset: 10, running: false,
    }));
    const { rerender } = render(step('first', 'ai'));
    const summary = screen.getByTestId('simple-summary');
    const log = screen.getByTestId('simple-log');
    expect(summary).toContainElement(log);
    expect(screen.getByText(/Everything is on track/).nextElementSibling).toBe(log);
    expect(log).toHaveTextContent('Agent log');
    expect(await screen.findByText('output-first')).toBeVisible();
    fireEvent.click(screen.getByTestId('simple-collapse'));
    expect(screen.queryByTestId('simple-line')).toBeNull();
    expect(screen.getByRole('button', { name: 'Copy all stdout' })).toBeEnabled();
    rerender(step('next', 'command'));
    expect(await screen.findByText('Log lines · 1')).toBeVisible();
    expect(screen.getByTestId('simple-log')).toHaveTextContent('Command log');
    expect(screen.queryByTestId('simple-line')).toBeNull();
    fireEvent.click(screen.getByTestId('simple-tail'));
    expect(screen.getByTestId('simple-line')).toHaveTextContent('output-next');
    expect(summary).not.toHaveTextContent('output-first');
  });

  it('lets the user retry an unavailable log and copy only after recovery', async () => {
    vi.mocked(readSnapshot).mockRejectedValueOnce({ status: 404 })
      .mockResolvedValueOnce({ content: 'recovered', lines: 1, offset: 9, running: false });
    render(<ThemeModeProvider>
      {view('running', { current_node_id: 'check' }, undefined, false, [
        { node_execution_id: 'n', node_id: 'check', node_kind: 'command', status: 'running', attempt_no: 1 },
      ])}
    </ThemeModeProvider>);
    const retry = await screen.findByRole('button', { name: 'Retry' });
    expect(screen.getByRole('button', { name: 'Copy all stdout' })).toBeDisabled();
    fireEvent.click(retry);
    expect(await screen.findByText('recovered')).toBeVisible();
    expect(screen.getByRole('button', { name: 'Copy all stdout' })).toBeEnabled();
    expect(retry).not.toBeInTheDocument();
  });

  it('updates the count and copies a late log while collapsed on a new attempt', async () => {
    const step = (id: string) => <ThemeModeProvider>
      {view('running', { current_node_id: id }, undefined, false, [
        { node_execution_id: id, node_id: id, node_kind: 'command', status: 'running', attempt_no: 1 },
      ])}
    </ThemeModeProvider>;
    const writeText = vi.fn();
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } });
    vi.useFakeTimers();
    try {
      let lines = 0;
      vi.mocked(readSnapshot).mockImplementation(async (_, attempt) => ({
        content: attempt === 'first' ? 'old' : 'latest\n'.repeat(lines),
        offset: 10, lines: attempt === 'first' ? 1 : lines, running: true,
      }));
      const { rerender } = render(step('first'));
      fireEvent.click(screen.getByTestId('simple-collapse'));
      rerender(step('next'));
      await act(() => vi.advanceTimersByTimeAsync(0));
      const copy = screen.getByRole('button', { name: 'Copy all stdout' });
      expect(copy).toBeDisabled();
      for (lines of [1, 2]) {
        await act(() => vi.advanceTimersByTimeAsync(2500));
        expect(screen.getByTestId('simple-log')).toHaveTextContent('Log lines · ' + lines);
        expect(screen.queryByTestId('simple-line')).toBeNull();
      }
      await act(async () => { fireEvent.click(copy); });
      expect(writeText).toHaveBeenCalledWith('latest\nlatest\n');
    } finally {
      vi.useRealTimers();
      vi.unstubAllGlobals();
    }
  });

  it.each(['running', 'waiting_gate'])('places the current node below completed results in %s', status => {
    const run = { current_node_id: 'check', flow_snapshot: { nodes: [{ id: 'check', title: 'Verify CSV' }] } };
    render(view(status, run, undefined, false, [
      { status: 'succeeded', step_summary_json: { actions: ['Generated CSV'] } },
    ]));
    const result = screen.getByText('Generated CSV');
    const current = screen.getByRole('heading', { name: 'Verify CSV' });
    expect(result.compareDocumentPosition(current) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
  });

  it.each([
    ['waiting_publish', 'Publishing changes', 'branch'],
    ['awaiting_merge', 'Awaiting merge', 'pr'],
    ['completed', 'Task completed', 'branch'],
    ['completed', 'Completed without publication', 'local'],
  ])('keeps the steps above %s (%s) and repository details below it', (status, title, mode) => {
    render(view(status, { publish_mode: mode, repositories: [{ alias: 'service' }] }, undefined, false, [
      { status: 'succeeded', step_summary_json: { actions: ['Generated CSV'] } },
    ]));
    const result = screen.getByText('Generated CSV');
    const heading = screen.getByRole('heading', { name: title });
    const details = screen.getByTestId('simple-publication');
    expect(result.compareDocumentPosition(heading) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(heading.compareDocumentPosition(details) & Node.DOCUMENT_POSITION_FOLLOWING).toBeTruthy();
    expect(screen.getByTestId('simple-summary')).toHaveTextContent(status === 'completed' ? 'Result' : 'Execution');
  });

  it('uses the crash event for restart attribution and never infers a restart from the log', () => {
    const crash = { code: 'RUNTIME_CRASHED', retryable: false, recoverable: true };
    const { rerender } = render(view('crashed', {}, { ...crash, event: 'run_crashed',
      evidence: 'reason = worker_restart_reconciliation', log: 'Prior ENOSPC issue solved' }));
    expect(screen.getByRole('heading', { name: 'Worker restart interrupted execution' })).toBeVisible();
    expect(screen.getByTestId('simple-error')).not.toHaveTextContent('Before the first step');
    rerender(view('crashed', {}, { ...crash, log: 'worker_restart_reconciliation' }));
    expect(screen.getByRole('heading', { name: 'Execution interrupted by the platform' })).toBeVisible();
  });

  it('labels text guesses and displays conflicting evidence from both streams', () => {
    const failed = { code: 'COMMAND_EXECUTION_FAILED', retryable: false, recoverable: false, source: 'stderr + stdout' };
    const { rerender } = render(view('failed', {}, { ...failed, log: '0 tests failed\nError: Permission denied' }));
    expect(screen.getByText('Possible cause based on the error messages')).toBeVisible();
    expect(screen.getByRole('heading', { name: 'Insufficient permissions' })).toBeVisible();
    rerender(view('failed', {}, { ...failed, log: 'stderr\nPermission denied\nstdout\nENOSPC' }));
    expect(screen.getByRole('heading', { name: 'The exact cause could not be determined' })).toBeVisible();
    expect(screen.getByTestId('simple-error')).toHaveTextContent('stderr Permission denied stdout ENOSPC');
  });

  it('identifies the missing output even when agent stdout describes other errors', () => {
    const message = 'Required produced artifact missing: main/sm-local-check/required-csv-report.md';
    render(view('failed', {}, { code: 'NODE_VALIDATION_FAILED', message, log: 'Tests failed',
      retryable: true, recoverable: false }));
    expect(screen.getByRole('heading', { name: 'The step did not create a required file' })).toBeVisible();
    expect(screen.getByTestId('simple-error')).toHaveTextContent(message);
  });

  it('keeps task details independent from the status and exits full screen when the gate closes', () => {
    const { rerender } = render(view('created'));
    const task = screen.getByTestId('simple-task');
    expect(task).toHaveTextContent('Generate CSV');
    expect(task).toHaveTextContent('csv-flow');
    expect(task).not.toHaveTextContent('Order service');
    fireEvent.click(screen.getByTestId('simple-params'));
    expect(task).toHaveTextContent('Order service');
    expect(task).not.toHaveTextContent(/private-/);
    rerender(view('running'));
    expect(screen.getByText(/Everything is on track/)).toBeVisible();
    rerender(view('waiting_gate'));
    expect(screen.queryByText(/Everything is on track/)).toBeNull();
    expect(screen.getByRole('button', { name: 'Open Gate' })).toBeVisible();
    expect(screen.queryByTestId('simple-fullscreen')).toBeNull();
    rerender(view('waiting_gate', {}, undefined, true));
    fireEvent.click(screen.getByTestId('simple-fullscreen'));
    expect(task).not.toBeVisible();
    rerender(view('waiting_gate', { current_gate: { gate_id: 'next' } }));
    expect(task).toBeVisible();
    rerender(view('waiting_gate', { current_gate: { gate_id: 'next' } }, undefined, true));
    fireEvent.click(screen.getByTestId('simple-fullscreen'));
    rerender(view('queued'));
    expect(task).toBeVisible();
    expect(screen.getByRole('heading', { name: 'Queued' })).toBeVisible();
    rerender(view('running'));
    expect(screen.getByText(/Everything is on track/)).toBeVisible();
    expect(screen.queryByTestId('simple-log')).toBeNull();
  });

  it('localizes a queue reason without a gate and has a fallback for new reason codes', () => {
    const { rerender } = render(view('queued', { queued_reason: 'executor_capacity' }));
    expect(screen.getByText('Waiting for worker capacity')).toBeVisible();
    rerender(view('queued', { queued_reason: 'new_reason' }));
    expect(screen.getByText('The reason for waiting is unknown')).toBeVisible();
    expect(screen.getByTestId('simple-run')).not.toHaveTextContent('new_reason');
  });

  it('disables copying a preview and avoids claiming that a cleared workspace still exists', () => {
    const { rerender } = render(view('running', { feature_request_preview: true, feature_request: 'x'.repeat(200) }));
    expect(screen.getByRole('button', { name: /copy full/i })).toBeDisabled();
    rerender(view('completed', { cleared_at: '2026-01-01', publish_mode: 'local', repositories: [{ alias: 'service' }] }));
    expect(screen.getByRole('button', { name: /copy full/i })).toBeEnabled();
    expect(screen.getByTestId('simple-publication')).not.toHaveTextContent(/workspace/i);
  });

  it('uses the same assertion for the headline and excerpt', () => {
    const log = 'warning: Expected length: 1 Received length: 3 (resolved)\nFAIL invoice: Expected length: 2\nReceived length: 12';
    render(view('failed', { error_code: 'COMMAND_EXECUTION_FAILED' }, { log, retryable: false, recoverable: false }));
    expect(document.querySelector('.simple-error pre')).toHaveTextContent('Expected length: 2 Received length: 12');
    expect(document.querySelector('.simple-error h2')).toHaveTextContent('Expected 2, received 12');
  });

  it('keeps publication history distinct from a new attempt or cancellation', () => {
    const repo = { alias: 'api', publish_status: 'failed', push_status: 'skipped', pr_status: 'skipped', publish_commit_sha: 'abc' };
    const run = { publish_mode: 'pr', repositories: [repo], error_message: 'old PR error', error_code: 'PR_CLOSED_WITHOUT_MERGE' };
    const { rerender } = render(view('publish_failed', run));
    expect(screen.queryByText('No changes to publish')).toBeNull();
    expect(screen.getByRole('button', { name: /Show changes/ })).toBeVisible();
    rerender(view('waiting_publish', run));
    expect(screen.getByTestId('simple-publication')).toHaveTextContent('abc');
    expect(document.querySelector('.simple-bad')).toBeNull();
    rerender(view('cancelled', run));
    expect(screen.getByTestId('simple-summary')).not.toHaveTextContent('old PR error');
  });

  it('clears failure on retry, retains a previous PR and treats a skipped repository separately', () => {
    const repositories = [
      { alias: 'service', pr_number: 14, pr_url: '/pull/14', push_status: 'skipped', pr_status: 'skipped' },
      { alias: 'web', publish_status: 'succeeded', push_status: 'skipped', pr_status: 'skipped' },
    ];
    const step = (status: string, patch?: RunLike) => view(status, { publish_mode: 'pr', repositories, ...patch });
    const { rerender } = render(step('publish_failed', { error_code: 'PUBLISH_REMOTE_CHANGED' }));
    expect(screen.getByTestId('simple-error')).toHaveTextContent('PUBLISH_REMOTE_CHANGED');
    rerender(step('waiting_publish'));
    expect(screen.queryByTestId('simple-error')).toBeNull();
    expect(screen.getByText('Publishing changes')).toBeVisible();
    rerender(step('awaiting_merge'));
    expect(screen.getByText('Awaiting merge')).toBeVisible();
    expect(screen.getByText('No changes to publish')).toBeVisible();
    expect(screen.getByRole('link', { name: 'PR #14' })).toHaveAttribute('href', '/pull/14');
    rerender(step('completed', { cleared_at: '2026-01-02T03:04:05Z' }));
    expect(screen.getByText('Task completed')).toBeVisible();
    expect(screen.getByTestId('simple-publication')).toHaveTextContent('Merged');
    expect(screen.queryByRole('button', { name: /Show changes/ })).toBeNull();
  });

  it.each(['created', 'queued', 'waiting_external_gate', 'stopping', 'cancelled', 'failed', 'crashed'])(
    'keeps the task accessible in %s without an active attempt', status => {
      render(view(status));
      expect(screen.getByTestId('simple-task')).toBeVisible();
      expect(screen.queryByTestId('simple-log')).toBeNull();
      expect(screen.queryByText(/Everything is on track/)).toBeNull();
    });
});
