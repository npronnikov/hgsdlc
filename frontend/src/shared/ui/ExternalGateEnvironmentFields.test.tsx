import { Form } from 'antd';
import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { ExternalGateEnvironmentFields } from './ExternalGateEnvironmentFields';
import { collectExternalGateEnvKeys } from '@shared/lib/envVariables';

const nodes = [{ node_id: 'gate', active_adapters: [
  { id: 'one', referenced_env_keys: ['FLOW', 'OPTIONAL'] },
  { id: 'two', referenced_env_keys: ['SECOND'] },
] }];

describe('adapter environment hints', () => {
  it('renders the declared name and hint but submits the technical env key', async () => {
    const submit = vi.fn();
    render(<Form initialValues={{ external_gate_bindings: { gate: 'one' } }} onFinish={submit}>
      <ExternalGateEnvironmentFields nodes={nodes} existingKeys={['FLOW']} envFields={[
        { key: 'OPTIONAL', title: 'Название проверки', hint: 'Например, Проверка Jenkins' },
      ]} />
      <button type="submit">Save values</button>
    </Form>);
    const input = screen.getByLabelText('Название проверки');
    expect(input).toHaveAttribute('placeholder', 'Например, Проверка Jenkins');
    expect(screen.queryByText('Например, Проверка Jenkins')).not.toBeInTheDocument();
    fireEvent.change(input, { target: { value: 'Smoke test' } });
    fireEvent.click(screen.getByText('Save values'));
    await vi.waitFor(() => expect(submit).toHaveBeenCalledWith(expect.objectContaining({ env: { OPTIONAL: 'Smoke test' } })));
  });

  it('uses only selected adapters and deduplicates Flow keys', () => {
    expect(collectExternalGateEnvKeys(nodes)).toEqual([]);
    expect(collectExternalGateEnvKeys(nodes, { gate: 'one' }, ['FLOW'])).toEqual(['OPTIONAL']);
    expect(collectExternalGateEnvKeys(nodes, { gate: 'two' })).toEqual(['SECOND']);
    expect(collectExternalGateEnvKeys(nodes, { gate: 'deleted' })).toEqual([]);
    expect(collectExternalGateEnvKeys([{ node_id: 'gate', active_adapters: [nodes[0]!.active_adapters[0]!] }]))
      .toEqual(['FLOW', 'OPTIONAL']);
  });

  it('updates fields on selection and leaves optional references to backend validation', async () => {
    const submit = vi.fn();
    function Host() {
      const [form] = Form.useForm();
      return <Form form={form} initialValues={{ external_gate_bindings: { gate: 'one' } }} onFinish={submit}>
        <ExternalGateEnvironmentFields nodes={nodes} existingKeys={['FLOW']} />
        <button type="button" onClick={() => form.setFieldValue('external_gate_bindings', { gate: 'two' })}>Switch</button>
        <button type="submit">Launch</button>
      </Form>;
    }
    render(<Host />);
    expect(screen.getByLabelText('env.OPTIONAL')).toBeInTheDocument();
    expect(screen.queryByLabelText('env.FLOW')).not.toBeInTheDocument();
    fireEvent.click(screen.getByText('Launch'));
    await vi.waitFor(() => expect(submit).toHaveBeenCalled());
    fireEvent.click(screen.getByText('Switch'));
    expect(screen.queryByLabelText('env.OPTIONAL')).not.toBeInTheDocument();
    expect(screen.getByLabelText('env.SECOND')).toBeInTheDocument();
  });
});
