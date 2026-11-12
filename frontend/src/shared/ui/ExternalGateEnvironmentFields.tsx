import { Form, Input } from 'antd';
import { collectExternalGateEnvKeys, envVariableHint, envVariableLabel,
  type EnvField, type ExternalGateEnvironmentNode } from '@shared/lib/envVariables';

/** Shared by Run Console, Debug and Schedule; static references may have a fallback. */
export function ExternalGateEnvironmentFields({ nodes, existingKeys = [], envFields }: {
  nodes: ExternalGateEnvironmentNode[];
  existingKeys?: string[];
  envFields?: EnvField[];
}): JSX.Element | null {
  const form = Form.useFormInstance();
  const bindings = Form.useWatch('external_gate_bindings', { form, preserve: true }) as Record<string, string> | undefined;
  const keys = collectExternalGateEnvKeys(nodes, bindings, existingKeys);
  if (!keys.length) return null;
  return <div data-testid="external-gate-environment-fields" style={{ marginTop: 12 }}>
    {keys.map(key => <Form.Item key={key} label={envVariableLabel(envFields, key)} name={['env', key]}>
      <Input placeholder={envVariableHint(envFields, key)} />
    </Form.Item>)}
  </div>;
}
