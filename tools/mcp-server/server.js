import readline from 'node:readline';
import { pathToFileURL } from 'node:url';

const SERVER_INFO = { name: 'hgsdlc-mcp-server', version: '1.0.0' };
const PROTOCOL_VERSION = '2025-06-18';
export const SUPPORTED_PROTOCOL_VERSIONS = new Set(['2025-03-26', PROTOCOL_VERSION]);
const FLOW_TOOL = {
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
const TICKET_TOOL = {
  name: 'get_ticket',
  description: 'Return a demo ticket task by ticket number. The task writes docs/ticket-result.txt.',
  inputSchema: {
    type: 'object',
    properties: {
      ticket_number: {
        type: 'string', minLength: 1, maxLength: 32,
        pattern: '^[A-Za-z][A-Za-z0-9_-]*$',
        description: 'Ticket number, for example DEMO-101',
      },
    },
    required: ['ticket_number'],
    additionalProperties: false,
  },
};
const TICKETS = new Map([
  ['DEMO-101', 'Тикет DEMO-101 получен через MCP.\n'],
  ['DEMO-102', 'Тикет DEMO-102 получен через MCP.\n'],
]);

function getTicket(ticketNumber) {
  const normalized = ticketNumber.trim().toUpperCase();
  if (!/^[A-Z][A-Z0-9_-]{0,31}$/.test(normalized)) {
    throw new Error('Invalid ticket number');
  }
  const content = TICKETS.get(normalized);
  if (!content) throw new Error(`Ticket not found: ${normalized}`);
  return {
    ticket_number: normalized,
    task: `Напиши в файл docs/ticket-result.txt ровно следующий текст, включая завершающий перевод строки:\n${content}`,
    output_path: 'docs/ticket-result.txt',
    content,
  };
}

function result(id, value) {
  return { jsonrpc: '2.0', id, result: value };
}

function rpcError(id, code, message) {
  return { jsonrpc: '2.0', id, error: { code, message } };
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

export async function handle(message) {
  if (!message || message.jsonrpc !== '2.0' || typeof message.method !== 'string') {
    return rpcError(message?.id ?? null, -32600, 'Invalid Request');
  }
  if (!Object.hasOwn(message, 'id')) return null;

  const id = message.id;
  switch (message.method) {
    case 'initialize':
      return result(id, {
        protocolVersion: SUPPORTED_PROTOCOL_VERSIONS.has(message.params?.protocolVersion)
          ? message.params.protocolVersion : PROTOCOL_VERSION,
        capabilities: { tools: {} },
        serverInfo: SERVER_INFO,
      });
    case 'ping':
      return result(id, {});
    case 'tools/list':
      return result(id, { tools: [FLOW_TOOL, TICKET_TOOL] });
    case 'tools/call': {
      const { name, arguments: args } = message.params ?? {};
      if (name !== FLOW_TOOL.name && name !== TICKET_TOOL.name) {
        return rpcError(id, -32602, 'Unknown tool');
      }
      const field = name === FLOW_TOOL.name ? 'flow_yaml' : 'ticket_number';
      if (!args || typeof args !== 'object' || Array.isArray(args) ||
          typeof args[field] !== 'string' || !args[field].trim() ||
          Object.keys(args).some((key) => key !== field)) {
        return rpcError(id, -32602, `${field} must be a non-empty string`);
      }
      try {
        const value = name === FLOW_TOOL.name
          ? await validateFlow(args.flow_yaml)
          : getTicket(args.ticket_number);
        return result(id, toolResult(value));
      } catch (error) {
        return result(id, toolResult({ error: error.message }, true));
      }
    }
    default:
      return rpcError(id, -32601, 'Method not found');
  }
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
  const input = readline.createInterface({ input: process.stdin, crlfDelay: Infinity });
  for await (const line of input) {
    if (!line.trim()) continue;
    let response;
    try {
      response = await handle(JSON.parse(line));
    } catch {
      response = rpcError(null, -32700, 'Parse error');
    }
    if (response) process.stdout.write(`${JSON.stringify(response)}\n`);
  }
}
