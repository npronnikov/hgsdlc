import { describe, expect, it, vi } from 'vitest';
import { render, screen } from '@testing-library/react';
import { ConfigProvider, Table } from 'antd';
import { MemoryRouter } from 'react-router-dom';
import type { ScheduleRecord } from '../model';
import { ScheduleColumns } from './ScheduleColumns';

describe('ScheduleColumns', () => {
  it('shows the blocking run reason and pending queue without a stale run link', () => {
    const row: ScheduleRecord = {
      id: 'schedule-1', project_id: 'project-1', flow_canonical_name: 'flow@1',
      cron_expr: '0 0 * * * *', last_run_id: 'previous-run', status: 'active',
      queue_one_pending: true, last_run_status: 'completed',
      last_launch_error_code: 'SCHEDULE_RUN_PARALLELISM_BLOCKED',
      last_launch_error_message: "Cannot start run: blocking run run-123 is in status publish_failed",
    };
    render(<MemoryRouter><ConfigProvider><Table rowKey="id" pagination={false} dataSource={[row]}
      columns={ScheduleColumns({ projectById: new Map(), navigate: vi.fn(), runAction: vi.fn(),
        t: ((key: string) => key) as never })} /></ConfigProvider></MemoryRouter>);
    expect(screen.getByRole('link', { name: 'completed' })).toHaveAttribute('href', '/run-console?runId=previous-run');
    expect(screen.getByText('schedule.parallelismBlocked')).toBeInTheDocument();
    expect(screen.getByText(row.last_launch_error_message!)).toBeInTheDocument();
    expect(screen.getByText('schedule.waitingForOverlap')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'failed_to_create' })).not.toBeInTheDocument();
  });

  it.each([null, 'previous-run'])(
    'shows configuration failure without linking an old Run when last_run_id is %s',
    (lastRunId) => {
      const row: ScheduleRecord = {
        id: 'schedule-1', project_id: 'project-1', flow_canonical_name: 'flow@1',
        cron_expr: '0 0 * * * *', last_run_id: lastRunId,
        last_run_status: 'failed_to_create', last_launch_error_code: 'EXTERNAL_GATE_FLOW_CHANGED',
      };
      render(<MemoryRouter><ConfigProvider><Table rowKey="id" pagination={false} dataSource={[row]}
        columns={ScheduleColumns({ projectById: new Map([['project-1', { name: 'Project' }]]),
          navigate: vi.fn(), runAction: vi.fn(), t: ((key: string) => key) as never })} /></ConfigProvider></MemoryRouter>);
      expect(screen.getByText('EXTERNAL_GATE_FLOW_CHANGED')).toBeInTheDocument();
      expect(screen.queryByRole('button', { name: 'failed_to_create' })).not.toBeInTheDocument();
    },
  );
});
