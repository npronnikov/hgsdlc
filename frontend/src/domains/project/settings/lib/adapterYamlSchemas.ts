/**
 * JSON-schema адаптеров внешних гейтов для in-editor подсказок (monaco-yaml):
 * автодополнение ключей, hover-описания и подчёркивание лишних полей прямо при
 * наборе. Схемы — зеркало серверной валидации BaseExternalGateAdapter +
 * JenkinsExternalGateProvider/GitLabExternalGateProvider: completion-параметры
 * сюда НЕ входят, это поля адаптера в БД (форма редактирует их отдельно).
 */


export const ADAPTER_YAML_MODEL_PATH: Record<string, string> = {
  jenkins: 'external-adapter-jenkins.yaml',
  gitlab: 'external-adapter-gitlab.yaml',
};


const jenkinsSchema = {
  type: 'object',
  additionalProperties: false,
  required: ['connection', 'job'],
  properties: {
    connection: {
      type: 'object',
      additionalProperties: false,
      required: ['baseUrl', 'username'],
      properties: {
        baseUrl: {
          type: 'string',
          description: 'База Jenkins, например https://jenkins.example.internal',
          pattern: '^https?://',
          patternErrorMessage: 'connection.baseUrl must be an http(s) URL',
        },
        username: { type: 'string', description: 'Пользователь API-токена' },
        crumb: {
          type: 'string',
          enum: ['auto', 'on', 'off'],
          default: 'auto',
          description: 'CSRF-токен Jenkins (crumb). auto — определить по серверу перед запуском job; '
            + 'on — всегда отправлять; off — не использовать. Обычно поле можно не указывать: auto подходит почти всегда',
        },
      },
    },
    request: {
      type: 'object', additionalProperties: false, required: ['parameters'],
      properties: {
        parameters: {
          type: 'array', maxItems: 100,
          items: {
            type: 'object', additionalProperties: false, required: ['name', 'value', 'in'],
            properties: {
              name: { type: 'string', minLength: 1, maxLength: 128 },
              value: { type: 'string', description: 'Текст или выражение run/env/repositories/gate. Для CALLBACK обязателен ${gate.callback_url}.' },
              in: { type: 'string', enum: ['body', 'header', 'query'], default: 'body' },
            },
          },
        },
      },
    },
    job: {
      type: 'object',
      additionalProperties: false,
      required: ['path'],
      properties: {
        path: {
          type: 'string',
          description: 'Путь job вида folder/job-name без ../.. и query',
          pattern: '^[^?]*$',
          patternErrorMessage: 'job.path must be a plain folder/job path',
        },
        parameters: {
          type: 'object',
          additionalProperties: { type: 'string' },
          description: 'Буквальные параметры buildWithParameters. Выражения задаются в request.parameters.',
        },
      },
    },
  },
};

const gitlabSchema = {
  type: 'object',
  additionalProperties: false,
  required: ['connection', 'project'],
  properties: {
    request: jenkinsSchema.properties.request,
    connection: {
      type: 'object',
      additionalProperties: false,
      required: ['baseUrl'],
      properties: {
        baseUrl: {
          type: 'string',
          description: 'База GitLab, например https://gitlab.example.internal',
          pattern: '^https?://',
          patternErrorMessage: 'connection.baseUrl must be an http(s) URL',
        },
      },
    },
    project: {
      type: 'object',
      additionalProperties: false,
      required: ['id', 'ref'],
      properties: {
        id: {
          type: 'string',
          description: 'Числовой id или namespace/project',
          pattern: '^[^?\\s]*$',
          patternErrorMessage: 'project.id must be a numeric id or namespace/project path',
        },
        ref: {
          type: 'string',
          description: 'Ветка/тег, на которой создаётся пайплайн',
          pattern: '^[^?\\s]*$',
          patternErrorMessage: 'project.ref must be a plain branch/tag name',
        },
        variables: {
          type: 'object',
          additionalProperties: { type: 'string' },
          description: 'Буквальные переменные пайплайна. Выражения задаются в request.parameters.',
        },
      },
    },
  },
};

import type { JSONSchema } from 'monaco-yaml';

export const ADAPTER_YAML_SCHEMAS: Record<string, JSONSchema> = {
  jenkins: jenkinsSchema,
  gitlab: gitlabSchema,
};

let configured = false;

/**
 * Регистрирует yaml-языковой сервис monaco-yaml со схемами адаптеров. Идемпотентно:
 * monaco-yaml допускает только одну сконфигурированную инстанцию, а beforeMount
 * Editor вызывается на каждое монтирование.
 */
export function configureAdapterYamlSchemas(monacoInstance: unknown): void {
  if (configured) {
    return;
  }
  configured = true;
  const monaco = monacoInstance as Parameters<
    typeof import('monaco-yaml')['configureMonacoYaml']
  >[0];
  void import('monaco-yaml').then(({ configureMonacoYaml }) => {
    configureMonacoYaml(monaco, {
      enableSchemaRequest: false,
      schemas: Object.entries(ADAPTER_YAML_SCHEMAS).map(([providerType, schema]) => {
        const fileName = ADAPTER_YAML_MODEL_PATH[providerType] ?? `external-adapter-${providerType}.yaml`;
        return {
          // Модель Editor получает URI file:///<path>; language-service матчит
          // fileMatch по basename или minimatch по всей строке — даём оба варианта
          fileMatch: [fileName, `**/${fileName}`],
          uri: `hgsdlc://schemas/external-adapter/${providerType}.json`,
          schema,
        };
      }),
    });
  });
}
