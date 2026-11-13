import { act, fireEvent, render, screen } from '@testing-library/react';
import { Form } from 'antd';
import { expect, it } from 'vitest';
import { OptionalEnvironmentFields } from './OptionalEnvironmentFields';
import { buildEnvObject } from '../lib/envVariables';

it('distinguishes untouched, explicit empty and unset fields without trimming', async () => {
  let form!: ReturnType<typeof Form.useForm>[0];
  function Harness() {
    [form] = Form.useForm();
    return <Form form={form}><OptionalEnvironmentFields keys={['KEY']} /></Form>;
  }
  render(<Harness />);
  expect(screen.getByLabelText('env.KEY')).toBeDisabled();
  expect(buildEnvObject(form.getFieldValue('env'))).toEqual({});
  fireEvent.click(screen.getByRole('checkbox', { name: 'Send env.KEY' }));
  expect(buildEnvObject(form.getFieldValue('env'))).toEqual({ KEY: '' });
  fireEvent.change(screen.getByLabelText('env.KEY'), { target: { value: ' value ' } });
  expect(buildEnvObject(form.getFieldValue('env'))).toEqual({ KEY: ' value ' });
  await act(async () => { await form.validateFields(); });
  fireEvent.click(screen.getByRole('checkbox', { name: 'Send env.KEY' }));
  expect(buildEnvObject(form.getFieldValue('env'))).toEqual({});
});
