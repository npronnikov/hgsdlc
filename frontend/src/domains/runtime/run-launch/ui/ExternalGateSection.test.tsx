import { Form } from 'antd';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { describe, expect, it } from 'vitest';

import { ExternalGateSection, externalGateLaunchReady } from './ExternalGateSection';

function FormHarness({ onForm }: { onForm: (form: ReturnType<typeof Form.useForm>[0]) => void }): JSX.Element {
  const [form] = Form.useForm();
  onForm(form);
  return (
    <Form form={form}>
      <ExternalGateSection
        loading={false}
        nodes={[
          {
            node_id: 'e2e-gate',
            adapter_type: 'jenkins',
            status: 'choice_required',
            active_adapters: [
              { id: 'jenkins@one', display_name: 'One' },
              { id: 'jenkins@two', display_name: 'Two' },
            ],
          },
        ]}
      />
    </Form>
  );
}

/**
 * Контракт запуска: выбор адаптера обязан попадать в form.validateFields()
 * по пути external_gate_bindings[node_id] — иначе late binding-выбор
 * теряется в payload POST /runs.
 */
describe('ExternalGateSection', () => {
  it('writes the chosen adapter into form values under external_gate_bindings', async () => {
    let form: ReturnType<typeof Form.useForm>[0] | null = null;
    render(<FormHarness onForm={(f) => { form = f; }} />);
    expect(form).not.toBeNull();

    fireEvent.mouseDown(screen.getByTestId('run-launch-external-gate-e2e-gate').querySelector('.ant-select-selector')!);
    const option = await screen.findByText('Two (jenkins@two)', undefined, { timeout: 3000 });
    fireEvent.click(option);

    await waitFor(() => {
      // Главное: выбор виден форме под путём, который читает payload запуска
      expect(form!.getFieldValue(['external_gate_bindings', 'e2e-gate'])).toBe('jenkins@two');
    });
    const validated = (await form!.validateFields()) as { external_gate_bindings?: Record<string, string> };
    expect(validated.external_gate_bindings).toEqual({ 'e2e-gate': 'jenkins@two' });
  });

  it('renders missing-adapter error and bound-adapter info', () => {
    render(
      <Form>
        <ExternalGateSection
          loading={false}
          nodes={[
            { node_id: 'g1', adapter_type: 'jenkins', status: 'missing', active_adapters: [] },
            {
              node_id: 'g2', adapter_type: 'jenkins', status: 'ok',
              active_adapters: [{ id: 'jenkins@only', display_name: 'Only' }],
            },
          ]}
        />
      </Form>,
    );
    expect(screen.getByTestId('run-launch-external-gates')).toBeInTheDocument();
    expect(screen.getByText(/no ACTIVE jenkins adapter/i)).toBeInTheDocument();
    expect(screen.getByText(/jenkins@only/)).toBeInTheDocument();
    // Нет узлов выбора — селектов нет
    expect(screen.queryByTestId('run-launch-external-gate-g1')).not.toBeInTheDocument();
  });
});

describe('externalGateLaunchReady', () => {
  const ok = { node_id: 'g1', adapter_type: 'jenkins', status: 'ok', active_adapters: [] } as never;
  const choice = {
    node_id: 'g2', adapter_type: 'jenkins', status: 'choice_required',
    active_adapters: [{ id: 'jenkins@a', display_name: 'A' }, { id: 'jenkins@b', display_name: 'B' }],
  } as never;
  const missing = { node_id: 'g3', adapter_type: 'jenkins', status: 'missing', active_adapters: [] } as never;

  it('empty node list is ready (flows without external gates)', () => {
    expect(externalGateLaunchReady([], undefined)).toBe(true);
  });

  it('ok nodes are ready without any selection', () => {
    expect(externalGateLaunchReady([ok], undefined)).toBe(true);
  });

  it('choice node blocks launch until its value is chosen', () => {
    expect(externalGateLaunchReady([choice], undefined)).toBe(false);
    expect(externalGateLaunchReady([choice], { g2: 'jenkins@a' })).toBe(true);
  });

  it('missing adapter always blocks launch', () => {
    expect(externalGateLaunchReady([ok, missing], { g2: 'jenkins@a' })).toBe(false);
    expect(externalGateLaunchReady([missing], undefined)).toBe(false);
  });
});
