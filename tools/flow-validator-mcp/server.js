import readline from 'node:readline';

const SERVER_INFO = { name: 'hgsdlc-flow-validator', version: '1.0.0' };
const PROTOCOL_VERSION = '2025-06-18';
const TOOL = {
  name: 'validate_flow',
  description: 'Validate HGSDLC Flow YAML using the application schema and graph rules. Does not save or publish the flow.',
  inputSchema: {
    type: 'object',
    properties: {
      flow_yaml: { type: 'string', description: 'Full contents of FLOW.yaml' },
    },
    required: ['flow_yaml'],
    additionalProperties: false,
  },
};

function send(message) {
  process.stdout.write(`${JSON.stringify(message)}\n`);
}

function result(id, value) {
  send({ jsonrpc: '2.0', id, result: value });
}

function rpcError(id, code, message) {
  send({ jsonrpc: '2.0', id, error: { code, message } });
}

function toolResult(value, isError = false) {
  return {
    content: [{ type: 'text', text: JSON.stringify(value) }],
    ...(isError ? { isError: true } : { structuredContent: value }),
  };
}

async function validateFlow(flowYaml) {
  const token = process.env.HGSDLC_TOKEN?.trim();
  if (!token) throw new Error('HGSDLC_TOKEN is not set');

  let endpoint;
  try {
    const baseUrl = process.env.HGSDLC_BASE_URL || 'http://127.0.0.1:8080';
    endpoint = new URL('api/flows/validate', `${baseUrl.replace(/\/+$/, '')}/`);
    if (!['http:', 'https:'].includes(endpoint.protocol)) throw new Error('Invalid protocol');
  } catch {
    throw new Error('HGSDLC_BASE_URL must be an HTTP(S) URL');
  }

  let response;
  try {
    response = await fetch(endpoint, {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${token}`,
        'Content-Type': 'application/json',
      },
      body: JSON.stringify({ flow_yaml: flowYaml }),
      redirect: 'error',
      signal: AbortSignal.timeout(10000),
    });
  } catch {
    throw new Error('Cannot reach HGSDLC backend');
  }

  if (!response.ok) {
    if (response.status === 401 || response.status === 403) {
      throw new Error(`HGSDLC validation access denied (HTTP ${response.status}); check HGSDLC_TOKEN`);
    }
    throw new Error(`HGSDLC validation failed (HTTP ${response.status})`);
  }

  let payload;
  try {
    payload = await response.json();
  } catch {
    throw new Error('HGSDLC validation returned invalid JSON');
  }
  const data = payload?.data;
  if (payload?.status !== 'ok' || typeof data?.valid !== 'boolean' ||
      !Array.isArray(data?.errors) || !data.errors.every((error) => typeof error === 'string') ||
      !data.normalized_assignments || typeof data.normalized_assignments !== 'object' ||
      Array.isArray(data.normalized_assignments)) {
    throw new Error('HGSDLC validation returned an unexpected response');
  }

  return {
    valid: data.valid,
    errors: data.errors,
    normalized_assignments: data.normalized_assignments,
  };
}

async function handle(message) {
  if (!message || message.jsonrpc !== '2.0' || typeof message.method !== 'string') {
    rpcError(message?.id ?? null, -32600, 'Invalid Request');
    return;
  }
  if (!Object.hasOwn(message, 'id')) return;

  const id = message.id;
  switch (message.method) {
    case 'initialize':
      result(id, {
        protocolVersion: PROTOCOL_VERSION,
        capabilities: { tools: {} },
        serverInfo: SERVER_INFO,
      });
      break;
    case 'ping':
      result(id, {});
      break;
    case 'tools/list':
      result(id, { tools: [TOOL] });
      break;
    case 'tools/call': {
      const { name, arguments: args } = message.params ?? {};
      if (name !== TOOL.name) {
        rpcError(id, -32602, 'Unknown tool');
        return;
      }
      if (!args || typeof args !== 'object' || Array.isArray(args) ||
          typeof args.flow_yaml !== 'string' || !args.flow_yaml.trim() ||
          Object.keys(args).some((key) => key !== 'flow_yaml')) {
        rpcError(id, -32602, 'flow_yaml must be a non-empty string');
        return;
      }
      try {
        result(id, toolResult(await validateFlow(args.flow_yaml)));
      } catch (error) {
        result(id, toolResult({ error: error.message }, true));
      }
      break;
    }
    default:
      rpcError(id, -32601, 'Method not found');
  }
}

const input = readline.createInterface({ input: process.stdin, crlfDelay: Infinity });
for await (const line of input) {
  if (!line.trim()) continue;
  try {
    await handle(JSON.parse(line));
  } catch {
    rpcError(null, -32700, 'Parse error');
  }
}
