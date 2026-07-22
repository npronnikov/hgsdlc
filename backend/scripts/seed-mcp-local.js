const baseUrl = process.env.API_BASE_URL || 'http://localhost:8080';

async function request(path, options = {}) {
  const response = await fetch(`${baseUrl}${path}`, {
    ...options,
    headers: {
      'Content-Type': 'application/json',
      ...(options.headers || {}),
    },
  });
  const text = await response.text();
  const body = text ? JSON.parse(text) : null;
  if (!response.ok) {
    throw new Error(`${options.method || 'GET'} ${path} failed: ${response.status} ${text}`);
  }
  return body?.data ?? body;
}

function authHeaders(token) {
  return {
    Authorization: `Bearer ${token}`,
  };
}

function shortMcpFlow({ id, title, codingAgent }) {
  return `id: ${id}
version: "1.0"
canonical_name: ${id}@1.0
title: ${title}
description: >
  Короткий smoke-flow для проверки node-scoped MCP: первая AI-нода получает MCP
  server ref, human gate останавливает прогон, вторая AI-нода запускается без MCP.
coding_agent: ${codingAgent}
start_node_id: ai-with-mcp
failure_node_id: terminal-done
fail_on_missing_declared_output: false
fail_on_missing_expected_mutation: false

nodes:
  - id: ai-with-mcp
    title: AI with MCP
    type: ai
    routing_type: static
    execution_context: []
    mcp_refs:
      - meta-skill-qwen-coder
    instruction: |
      Проверь, что в этой AI-ноде доступен MCP server meta-skill-qwen-coder.
      Для smoke-теста кратко опиши, какие MCP-инструменты видны агенту, и
      создай файл docs/mcp-smoke/${codingAgent}-with-mcp.md с результатом.
    produced_artifacts:
      - scope: project
        path: docs/mcp-smoke/${codingAgent}-with-mcp.md
        required: false
        modifiable: false
    expected_mutations: []
    on_success:
      transition: gate-check

  - id: gate-check
    title: Gate checkpoint
    type: human_approval
    execution_context:
      - type: artifact_ref
        node_id: ai-with-mcp
        path: docs/mcp-smoke/${codingAgent}-with-mcp.md
        scope: project
        required: false
        modifiable: false
        transfer_mode: by_ref
    instruction: |
      Проверь результат первой AI-ноды. Подтверди gate, если MCP server был
      подключен только к ai-with-mcp и артефакт создан или агент явно сообщил
      доступные MCP-инструменты.
    produced_artifacts: []
    expected_mutations: []
    on_approve:
      transition: ai-without-mcp
    on_rework:
      transition: ai-with-mcp

  - id: ai-without-mcp
    title: AI without MCP
    type: ai
    routing_type: static
    execution_context:
      - type: artifact_ref
        node_id: ai-with-mcp
        path: docs/mcp-smoke/${codingAgent}-with-mcp.md
        scope: project
        required: false
        modifiable: false
        transfer_mode: by_ref
    instruction: |
      Эта AI-нода намеренно не содержит mcp_refs. Проверь, что пользовательские
      MCP-инструменты из meta-skill-qwen-coder здесь не доступны, и создай
      docs/mcp-smoke/${codingAgent}-without-mcp.md с коротким выводом.
    produced_artifacts:
      - scope: project
        path: docs/mcp-smoke/${codingAgent}-without-mcp.md
        required: false
        modifiable: false
    expected_mutations: []
    on_success:
      transition: terminal-done

  - id: terminal-done
    title: Complete
    type: terminal
    execution_context: []
    produced_artifacts: []
    expected_mutations: []
`;
}

async function upsertMcpServer(token) {
  const existing = await request('/api/settings/mcp-servers', {
    headers: authHeaders(token),
  });
  const current = existing.find((item) => item.canonical_name === 'meta-skill-qwen-coder');
  const payload = {
    canonical_name: 'meta-skill-qwen-coder',
    description: 'Local smoke MCP server for meta_skill_qwen_coder tests',
    enabled: true,
    transport: 'STDIO',
    config: {
      command: 'npx',
      args: ['-y', 'github:Pkadelante/meta_skill_qwen_coder'],
      cwd: '${PROJECT_ROOT}',
      env_vars: [],
      env: {},
    },
  };
  if (current) {
    return request(`/api/settings/mcp-servers/${current.id}`, {
      method: 'PUT',
      headers: authHeaders(token),
      body: JSON.stringify({ ...payload, resource_version: current.resource_version }),
    });
  }
  return request('/api/settings/mcp-servers', {
    method: 'POST',
    headers: authHeaders(token),
    body: JSON.stringify(payload),
  });
}

async function getOrCreateGithubProvider(token) {
  const providers = await request('/api/settings/scm-providers', {
    headers: authHeaders(token),
  });
  const existing = providers.find((item) => item.name === 'GitHub MCP smoke');
  if (existing) {
    return existing;
  }
  return request('/api/settings/scm-providers', {
    method: 'POST',
    headers: authHeaders(token),
    body: JSON.stringify({
      name: 'GitHub MCP smoke',
      scm_provider: 'github',
      api_base_url: 'https://api.github.com',
      username: '',
      api_token: '',
    }),
  });
}

async function createProject(token, scmProviderId) {
  const projects = await request('/api/projects', {
    headers: authHeaders(token),
  });
  const existing = projects.find((item) => item.name === 'meta_skill_qwen_coder MCP smoke');
  if (existing) {
    return request(`/api/projects/${existing.id}`, {
      headers: authHeaders(token),
    });
  }
  return request('/api/projects', {
    method: 'POST',
    headers: authHeaders(token),
    body: JSON.stringify({
      name: 'meta_skill_qwen_coder MCP smoke',
      description: 'Локальный проект для проверки MCP на Qwen и Codex',
      scm_provider_id: scmProviderId,
      repositories: [
        {
          alias: 'main',
          repo_url: 'https://github.com/Pkadelante/meta_skill_qwen_coder.git',
          default_branch: 'main',
        },
      ],
    }),
  });
}

async function saveFlow(token, { id, title, codingAgent }) {
  const flowYaml = shortMcpFlow({ id, title, codingAgent });
  return request(`/api/flows/${id}/save`, {
    method: 'POST',
    headers: {
      ...authHeaders(token),
      'Idempotency-Key': `seed-${id}-v1`,
    },
    body: JSON.stringify({
      flow_id: id,
      coding_agent: codingAgent,
      team_code: 'default',
      platform_code: 'BACK',
      tags: ['mcp', 'smoke', codingAgent],
      flow_kind: 'code',
      risk_level: 'low',
      scope: 'team',
      lifecycle_status: 'active',
      flow_yaml: flowYaml,
      publish: true,
      release: true,
      base_version: null,
      resource_version: 0,
    }),
  });
}

async function main() {
  const login = await request('/api/auth/login', {
    method: 'POST',
    body: JSON.stringify({ username: 'admin', password: 'admin' }),
  });
  const token = login.token;
  if (!token) {
    throw new Error('Login response does not contain token');
  }

  const mcp = await upsertMcpServer(token);
  const scmProvider = await getOrCreateGithubProvider(token);
  const project = await createProject(token, scmProvider.id);
  const qwenFlow = await saveFlow(token, {
    id: 'mcp-smoke-qwen',
    title: 'MCP Smoke Qwen',
    codingAgent: 'qwen',
  });
  const codexFlow = await saveFlow(token, {
    id: 'mcp-smoke-codex',
    title: 'MCP Smoke Codex',
    codingAgent: 'codex',
  });

  console.log(JSON.stringify({
    mcp_server: mcp.canonical_name,
    project: {
      id: project.id,
      name: project.name,
      repo: project.repositories?.[0]?.repo_url,
    },
    flows: [
      { id: qwenFlow.flow_id, canonical_name: qwenFlow.canonical_name, status: qwenFlow.status },
      { id: codexFlow.flow_id, canonical_name: codexFlow.canonical_name, status: codexFlow.status },
    ],
  }, null, 2));
}

main().catch((error) => {
  console.error(error);
  process.exit(1);
});
