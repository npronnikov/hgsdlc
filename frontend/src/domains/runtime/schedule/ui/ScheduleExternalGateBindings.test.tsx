import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { Form } from 'antd';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fetchScheduleGatePreflight } from '../api';
import { ScheduleExternalGateBindings } from './ScheduleExternalGateBindings';

vi.mock('../api', async () => ({ ...await vi.importActual<typeof import('../api')>('../api'),
  fetchScheduleGatePreflight: vi.fn() }));

const single = [{ node_id: 'gate-a', adapter_type: 'jenkins', status: 'ok',
  active_adapters: [{ id: 'jenkins@one', display_name: 'One' }] }];
const multiple = [{ node_id: 'gate-a', adapter_type: 'jenkins', status: 'choice_required',
  active_adapters: [{ id: 'jenkins@one', display_name: 'One' },
    { id: 'jenkins@two', display_name: 'Two' }] }];

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>(yes => { resolve = yes; });
  return { promise, resolve };
}

function Harness({ onForm }: { onForm: (form: ReturnType<typeof Form.useForm>[0]) => void }) {
  const [form] = Form.useForm();
  onForm(form);
  return <Form form={form} initialValues={{ project_id: 'project-a', flow_id: 'flow-a' }}>
    <Form.Item name="project_id" hidden><input /></Form.Item>
    <Form.Item name="flow_id" hidden><input /></Form.Item>
    <ScheduleExternalGateBindings form={form} open flows={[
      { value: 'flow-a', canonicalName: 'flow-a@1' },
      { value: 'flow-b', canonicalName: 'flow-b@1' },
    ] as never} editingSchedule={null} />
  </Form>;
}

beforeEach(() => { vi.resetAllMocks(); });

describe('ScheduleExternalGateBindings', () => {
  it('pins a sole adapter and requires a choice when multiple are ACTIVE', async () => {
    vi.mocked(fetchScheduleGatePreflight).mockResolvedValueOnce(single as never)
      .mockResolvedValueOnce(multiple as never);
    let form!: ReturnType<typeof Form.useForm>[0];
    render(<Harness onForm={next => { form = next; }} />);
    await waitFor(() => expect(fetchScheduleGatePreflight)
      .toHaveBeenCalledWith('project-a', 'flow-a@1', expect.anything()));
    await waitFor(() => expect(form.getFieldValue(['external_gate_bindings', 'gate-a']))
      .toBe('jenkins@one'));
    expect(screen.getByText(/only ACTIVE adapter/i)).toBeInTheDocument();
    act(() => form.setFieldValue('flow_id', 'flow-b'));
    const selector = await screen.findByRole('combobox', { name: /gate-a/ });
    expect(form.getFieldValue(['external_gate_bindings', 'gate-a'])).toBeUndefined();
    fireEvent.mouseDown(selector.closest('.ant-select')?.querySelector('.ant-select-selector') ?? selector);
    fireEvent.click(await screen.findByText('Two'));
    await waitFor(() => expect(form.getFieldValue(['external_gate_bindings', 'gate-a']))
      .toBe('jenkins@two'));
  });

  it('ignores a delayed preflight from the previous flow', async () => {
    const old = deferred<typeof single>();
    vi.mocked(fetchScheduleGatePreflight).mockReturnValueOnce(old.promise as never)
      .mockResolvedValueOnce(multiple as never);
    let form!: ReturnType<typeof Form.useForm>[0];
    render(<Harness onForm={next => { form = next; }} />);
    await waitFor(() => expect(fetchScheduleGatePreflight)
      .toHaveBeenCalledWith('project-a', 'flow-a@1', expect.anything()));
    act(() => form.setFieldValue('flow_id', 'flow-b'));
    await screen.findByRole('combobox', { name: /gate-a/ });
    await act(async () => { old.resolve(single); await old.promise; });
    expect(form.getFieldValue(['external_gate_bindings', 'gate-a'])).toBeUndefined();
    expect(fetchScheduleGatePreflight).toHaveBeenCalledTimes(2);
  });
});
