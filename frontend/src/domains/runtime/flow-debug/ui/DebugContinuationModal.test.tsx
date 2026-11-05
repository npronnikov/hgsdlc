import { beforeAll, expect, it, vi } from 'vitest';
import i18n from '@shared/i18n';
import { fireEvent, render, screen } from '@testing-library/react';
import { DebugContinuationModal } from './DebugContinuationModal';
import type { DebugContinuationOptions } from '../api/flowDebugApi';

const options: DebugContinuationOptions = {
  compatible: true, reason: null, changed_paths: [], draft_resource_version: 4,
  run_resource_version: 8,
  attempts: [
    { node_execution_id: 'a-1', attempt_no: 1, status: 'FAILED', started_at: '2026-11-05T10:00:00Z', pre_attempt_sha: 'aaaaaaaa111', available: true, reason: null },
    { node_execution_id: 'a-2', attempt_no: 2, status: 'FAILED', started_at: '2026-11-05T11:00:00Z', pre_attempt_sha: 'bbbbbbbb222', available: true, reason: null },
  ],
};

const props = {
  open: true, nodeId: 'A', options, operation: null, active: false, dirty: false,
  loading: false, submitting: false, onClose: vi.fn(), onStop: vi.fn(),
  onChoose: vi.fn(), onRetry: vi.fn(), onNewRun: vi.fn(),
};

beforeAll(async () => { await i18n.changeLanguage('ru'); });

it('chooses A#2 by its exact execution ID', () => {
  const onChoose = vi.fn();
  render(<DebugContinuationModal {...props} onChoose={onChoose} />);
  fireEvent.click(screen.getByRole('radio', { name: /#2/ }));
  fireEvent.click(screen.getByRole('button', { name: 'Продолжить' }));
  expect(onChoose).toHaveBeenCalledWith('a-2');
});

it('requires Stop and quiescence before choosing a checkpoint', () => {
  const onStop = vi.fn();
  const { rerender } = render(<DebugContinuationModal {...props} active onStop={onStop} />);
  expect(screen.queryByRole('radio')).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Остановить run' }));
  expect(onStop).toHaveBeenCalledOnce();
  rerender(<DebugContinuationModal {...props} active={false} options={{ ...options, attempts: options.attempts?.map((attempt) => ({ ...attempt, available: false, reason: 'WORKER_ACTIVE' })) }} />);
  expect(screen.getByRole('button', { name: 'Продолжить' })).toBeDisabled();
});

it('offers the same restore intent after reload', () => {
  const onRetry = vi.fn();
  render(<DebugContinuationModal {...props} operation={{ operation_id: 'op-1', checkpoint_node_execution_id: 'a-2', status: 'NEEDS_RESTORE', error: 'RESTORE_FAILED' }} onRetry={onRetry} />);
  fireEvent.click(screen.getByRole('button', { name: 'Повторить восстановление' }));
  expect(onRetry).toHaveBeenCalledOnce();
  expect(props.onChoose).not.toHaveBeenCalled();
});

it('offers dispatch retry after reload without choosing another checkpoint', () => {
  const onRetry = vi.fn();
  render(<DebugContinuationModal {...props} operation={{
    operation_id: 'op-1', checkpoint_node_execution_id: 'a-2', status: 'NEEDS_DISPATCH',
    error: 'DISPATCH_REJECTED',
  }} onRetry={onRetry} />);
  expect(screen.queryByRole('radio')).not.toBeInTheDocument();
  fireEvent.click(screen.getByRole('button', { name: 'Повторить запуск' }));
  expect(onRetry).toHaveBeenCalledOnce();
});

it.each(['PREPARED', 'RESTORING'] as const)('allows retrying a reloaded %s intent without selecting a new checkpoint', (status) => {
  const onRetry = vi.fn();
  const { rerender } = render(<DebugContinuationModal {...props} operation={{
    operation_id: 'op-1', checkpoint_node_execution_id: 'a-2', status, error: null,
  }} onRetry={onRetry} />);
  expect(screen.queryByRole('radio')).not.toBeInTheDocument();
  const retry = screen.getByRole('button', { name: 'Повторить восстановление' });
  fireEvent.click(retry);
  expect(onRetry).toHaveBeenCalledOnce();
  rerender(<DebugContinuationModal {...props} operation={{
    operation_id: 'op-1', checkpoint_node_execution_id: 'a-2', status, error: null,
  }} onRetry={onRetry} submitting />);
  expect(screen.getByRole('button', { name: /Повторить восстановление/ })).toBeDisabled();
});

it('routes incompatible draft to the existing new-run flow', () => {
  const onNewRun = vi.fn();
  render(<DebugContinuationModal {...props} options={{ ...options, compatible: false, reason: 'FLOW_CHANGED_NEW_RUN_REQUIRED', changed_paths: ['nodes[0].model'] }} onNewRun={onNewRun} />);
  fireEvent.click(screen.getByRole('button', { name: 'Новый Debug run' }));
  expect(onNewRun).toHaveBeenCalledOnce();
  expect(screen.queryByRole('radio')).not.toBeInTheDocument();
});
