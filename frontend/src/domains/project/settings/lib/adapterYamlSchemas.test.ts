import { describe, expect, it } from 'vitest';

import { ADAPTER_YAML_MODEL_PATH, ADAPTER_YAML_SCHEMAS } from './adapterYamlSchemas';

/**
 * Схемы редактора — зеркало серверной валидации адаптеров: расхождение ключей
 * означает, что in-editor подсказки врут относительно того, что примет бэкенд.
 */
describe('adapterYamlSchemas', () => {
  it('jenkins schema mirrors server-side contract', () => {
    const schema = ADAPTER_YAML_SCHEMAS.jenkins as {
      required: string[];
      additionalProperties: boolean;
      properties: Record<string, { properties: Record<string, unknown>; required?: string[] }>;
    };
    // request is optional; existing connection/job configurations remain valid.
    expect(schema.additionalProperties).toBe(false);
    expect(schema.required).toEqual(['connection', 'job']);
    expect(Object.keys(schema.properties).sort()).toEqual(['connection', 'job', 'request']);
    expect(schema.properties.connection!.required).toEqual(['baseUrl', 'username']);
    // crumb — auto|on|off, как CrumbMode на бэкенде
    expect((schema.properties.connection!.properties.crumb as { enum: string[] }).enum)
      .toEqual(['auto', 'on', 'off']);
    expect(schema.properties.job!.required).toEqual(['path']);
    expect(schema.properties.request!.required).toEqual(['parameters']);
    const parameters = schema.properties.request!.properties.parameters as {
      items: { required: string[]; additionalProperties: boolean; properties: Record<string, { enum?: string[]; type?: string }> };
    };
    expect(parameters.items.required).toEqual(['name', 'value', 'in']);
    expect(parameters.items.additionalProperties).toBe(false);
    expect(parameters.items.properties.value!.type).toBe('string');
    expect(parameters.items.properties.in!.enum).toEqual(['body', 'header', 'query']);
  });

  it('gitlab schema mirrors server-side contract', () => {
    const schema = ADAPTER_YAML_SCHEMAS.gitlab as {
      required: string[];
      additionalProperties: boolean;
      properties: Record<string, { properties: Record<string, unknown>; required?: string[] }>;
    };
    expect(schema.additionalProperties).toBe(false);
    expect(schema.required).toEqual(['connection', 'project']);
    expect(Object.keys(schema.properties).sort()).toEqual(['connection', 'project', 'request']);
    expect(schema.properties.connection!.required).toEqual(['baseUrl']);
    expect(schema.properties.project!.required).toEqual(['id', 'ref']);
  });

  it('no schema carries completion settings: those are adapter DB fields', () => {
    for (const schema of Object.values(ADAPTER_YAML_SCHEMAS)) {
      const root = (schema as { properties: Record<string, unknown> }).properties;
      expect(root.completion).toBeUndefined();
      expect(JSON.stringify(schema)).not.toContain('pollInterval');
    }
  });

  it('model path is distinct per provider so fileMatch routes the right schema', () => {
    expect(ADAPTER_YAML_MODEL_PATH.jenkins).not.toEqual(ADAPTER_YAML_MODEL_PATH.gitlab);
    expect(Object.keys(ADAPTER_YAML_MODEL_PATH).sort()).toEqual(['gitlab', 'jenkins']);
  });
});
