import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { Form } from 'antd';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import i18n from 'i18next';
import { fetchScheduleGatePreflight } from '../api';
import { useScheduleExternalGateBindings } from '../hooks/useScheduleExternalGateBindings';
import { ScheduleExternalGateBindings } from './ScheduleExternalGateBindings';

vi.mock('../api', async () => ({ ...await vi.importActual<typeof import('../api')>('../api'),
  fetchScheduleGatePreflight: vi.fn() }));

const single = [{ node_id: 'gate-a', adapter_type: 'jenkins', status: 'ok',
  active_adapters: [{ id: 'jenkins@one', display_name: 'One', referenced_env_keys: ['KEY'] }] }];
const multiple = [{ node_id: 'gate-a', adapter_type: 'jenkins', status: 'choice_required',
  active_adapters: [{ id: 'jenkins@one', display_name: 'One', referenced_env_keys: ['KEY'] },
    { id: 'jenkins@two', display_name: 'Two' }] }];

function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>(yes => { resolve = yes; });
  return { promise, resolve };
}

function Harness({ onForm, editingSchedule = null }: { onForm: (form: ReturnType<typeof Form.useForm>[0]) => void;
  editingSchedule?: Parameters<typeof ScheduleExternalGateBindings>[0]['editingSchedule'] }) {
  const [form] = Form.useForm();
  onForm(form);
  const state = useScheduleExternalGateBindings({ form, open: true, flows: [
    { value: 'flow-a', canonicalName: 'flow-a@1' }, { value: 'flow-b', canonicalName: 'flow-b@1' },
  ] as never, editingSchedule });
  return <Form form={form} initialValues={{ project_id: 'project-a', flow_id: 'flow-a' }}>
    <Form.Item name="project_id" hidden><input /></Form.Item>
    <Form.Item name="flow_id" hidden><input /></Form.Item>
    <ScheduleExternalGateBindings state={state} open editingSchedule={editingSchedule} />
  </Form>;
}

beforeEach(async () => { vi.resetAllMocks(); await i18n.changeLanguage('en'); });

describe('ScheduleExternalGateBindings', () => {
  it('requires explicit replacement when an edited schedule pins a disabled adapter', async () => {
    vi.mocked(fetchScheduleGatePreflight).mockResolvedValue(single as never);
    let form!: ReturnType<typeof Form.useForm>[0];
    render(<Harness onForm={next => { form = next; }} editingSchedule={{
      project_id: 'project-a', flow_canonical_name: 'flow-a@1',
      external_gate_bindings: { 'gate-a': 'jenkins@disabled' },
    } as never} />);
    expect(await screen.findByText(/jenkins@disabled/)).toBeInTheDocument();
    expect(form.getFieldValue(['external_gate_bindings', 'gate-a'])).toBeUndefined();
    const selector = screen.getByRole('combobox', { name: /gate-a/ });
    expect(selector).not.toBeDisabled();
    fireEvent.mouseDown(selector.closest('.ant-select')?.querySelector('.ant-select-selector') ?? selector);
    fireEvent.click(await screen.findByText('One'));
    await waitFor(() => expect(form.getFieldValue(['external_gate_bindings', 'gate-a']))
      .toBe('jenkins@one'));
  });

  it('localizes schedule gate fields', async () => {
    await i18n.changeLanguage('ru');
    vi.mocked(fetchScheduleGatePreflight).mockResolvedValue(single as never);
    render(<Harness onForm={() => undefined} />);
    expect(await screen.findByText('Внешние гейты')).toBeInTheDocument();
    expect(screen.getByText(/Единственный активный адаптер/)).toBeInTheDocument();
  });

  it('localizes missing adapter and stale pinned adapter warnings', async () => {
    await i18n.changeLanguage('ru');
    vi.mocked(fetchScheduleGatePreflight).mockResolvedValueOnce([{
      node_id: 'gate-a', adapter_type: 'jenkins', status: 'missing', active_adapters: [],
    }] as never).mockResolvedValueOnce(single as never);
    const first = render(<Harness onForm={() => undefined} />);
    expect(await screen.findByText(/в этом проекте нет активного адаптера jenkins/)).toBeInTheDocument();
    first.unmount();
    let form!: ReturnType<typeof Form.useForm>[0];
    render(<Harness onForm={next => { form = next; }} editingSchedule={{
      project_id: 'project-a', flow_canonical_name: 'flow-a@1',
      external_gate_bindings: { 'gate-a': 'jenkins@disabled' },
    } as never} />);
    expect(await screen.findByText(/Закреплённый адаптер jenkins@disabled больше не активен/)).toBeInTheDocument();
    expect(screen.getByText('Выберите адаптер')).toBeInTheDocument();
    await act(async () => {
      await expect(form.validateFields()).rejects.toMatchObject({
        errorFields: expect.arrayContaining([expect.objectContaining({ errors: ['Выберите адаптер'] })]),
      });
    });
  });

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
    expect(screen.queryByLabelText('env.KEY')).not.toBeInTheDocument();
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
