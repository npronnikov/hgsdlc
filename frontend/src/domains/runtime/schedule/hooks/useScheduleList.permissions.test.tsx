import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { ConfigProvider, Form } from 'antd';
import { expect, it, vi } from 'vitest';
import { PermissionModalProvider } from '@shared/rbac/PermissionModal';
import { PermissionVisibilityContext } from '@shared/rbac/PermissionVisibility';
import { deleteSchedule } from '../api/schedulesApi';
import type { ScheduleRecord } from '../model';
import { useScheduleList } from './useScheduleList';

vi.mock('../api/schedulesApi', async () => ({
  ...await vi.importActual<typeof import('../api/schedulesApi')>('../api/schedulesApi'),
  deleteSchedule: vi.fn().mockResolvedValue(undefined), fetchProjects: vi.fn().mockResolvedValue([]),
  fetchFlows: vi.fn().mockResolvedValue([]), fetchRuntimeSettings: vi.fn().mockResolvedValue({}), listSchedules: vi.fn().mockResolvedValue([]),
}));

it('hides an opened schedule deletion confirmation on denial and prevents its delayed delete', async () => {
  let current!: ReturnType<typeof useScheduleList>;
  function Consumer() {
    const [form] = Form.useForm();
    current = useScheduleList({ form, flowById: new Map(), flowIdByCanonicalName: new Map(), projectById: new Map(),
      selectedProjectId: null, editingSchedule: null, selectedFlowId: null, flowDetails: null, repositoryAliasMapping: {}, selectedFlowIsMultirepository: false,
      closeDialog: () => {}, openEditDialog: () => {}, applyInitialProjectFields: () => {} });
    return null;
  }
  const View = ({ visible }: { visible: boolean }) => <div id="schedule-popup-host" style={{ display: visible ? 'block' : 'none' }}><ConfigProvider
    getPopupContainer={() => document.getElementById('schedule-popup-host')!}><PermissionVisibilityContext.Provider value={visible}><PermissionModalProvider><Consumer /></PermissionModalProvider></PermissionVisibilityContext.Provider></ConfigProvider></div>;
  const { rerender } = render(<View visible />);
  let action!: Promise<void>;
  act(() => { action = current.runAction('delete', { id: 'schedule-1' } as ScheduleRecord); });
  const dialog = await screen.findByRole('dialog');
  await waitFor(() => expect(dialog).toBeVisible());
  const confirm = screen.getByRole('button', { name: 'Delete' });
  rerender(<View visible={false} />);
  expect(dialog).not.toBeVisible();
  fireEvent.click(confirm);
  await act(async () => {});
  expect(deleteSchedule).not.toHaveBeenCalled();
  rerender(<View visible />);
  fireEvent.click(screen.getByRole('button', { name: 'Delete' }));
  await act(async () => { await action; });
  expect(deleteSchedule).toHaveBeenCalledWith('schedule-1');
});
