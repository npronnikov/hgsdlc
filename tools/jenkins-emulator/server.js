import http from 'node:http';
import { formatRequestParameters } from '../lib/request-parameters.mjs';

const VALID_MODES = new Set(['sequence', 'success', 'failure']);
const VALID_DELIVERY_MODES = new Set(['polling', 'callback']);
const MAX_BODY_BYTES = 256 * 1024;

function parseMode(value) {
  if (typeof value !== 'string' || !VALID_MODES.has(value.toLowerCase())) {
    throw new Error('MODE must be sequence, success or failure');
  }
  return value.toLowerCase();
}

function parseDeliveryMode(value) {
  if (typeof value !== 'string' || !VALID_DELIVERY_MODES.has(value.toLowerCase())) {
    throw new Error('EMULATOR_MODE must be polling or callback');
  }
  return value.toLowerCase();
}

function parseResultMode(value) {
  const mode = parseMode(value);
  if (mode === 'sequence') throw new Error('mode must be success or failure');
  return mode.toUpperCase();
}

function nonnegativeInteger(value, name) {
  const number = Number(value);
  if (!Number.isSafeInteger(number) || number < 0) {
    throw new Error(`${name} must be a non-negative integer`);
  }
  return number;
}

function jobUrlPath(jobPath) {
  const parts = jobPath.split('/').filter(Boolean);
  if (!parts.length || parts.some((part) => part === '.' || part === '..')) {
    throw new Error('JOB_PATH must contain at least one job name, without . or ..');
  }
  return parts.map((part) => `/job/${encodeURIComponent(part)}`).join('');
}

function send(res, status, body = '', headers = {}) {
  const json = typeof body !== 'string';
  res.writeHead(status, {
    'Content-Type': json ? 'application/json; charset=utf-8' : 'text/plain; charset=utf-8',
    ...headers,
  });
  res.end(json ? JSON.stringify(body) : body);
}

async function readBody(req) {
  let size = 0;
  const chunks = [];
  for await (const chunk of req) {
    size += chunk.length;
    if (size > MAX_BODY_BYTES) {
      throw new Error('request body too large');
    }
    chunks.push(chunk);
  }
  return Buffer.concat(chunks).toString('utf8');
}

export function createEmulator(options = {}) {
  const host = options.host ?? process.env.HOST ?? '127.0.0.1';
  const port = nonnegativeInteger(options.port ?? process.env.PORT ?? 8089, 'PORT');
  const jobPath = options.jobPath ?? process.env.JOB_PATH ?? 'e2e/gate-job';
  const path = jobUrlPath(jobPath);
  const username = options.username ?? process.env.JENKINS_USER ?? '';
  const token = options.token ?? process.env.JENKINS_TOKEN ?? '';
  const callbackToken = options.callbackToken ?? process.env.HGSDLC_CALLBACK_TOKEN ?? '';
  const callbackUrlParameter = options.callbackUrlParameter ?? process.env.CALLBACK_URL_PARAMETER ?? 'HGSDLC_CALLBACK_URL';
  const callbackUrlIn = options.callbackUrlIn ?? process.env.CALLBACK_URL_IN ?? 'body';
  if (!['body', 'header', 'query'].includes(callbackUrlIn)) throw new Error('CALLBACK_URL_IN must be body, header or query');
  const deliveryMode = parseDeliveryMode(options.emulatorMode ?? process.env.EMULATOR_MODE ?? 'polling');
  const adminToken = options.adminToken ?? process.env.ADMIN_TOKEN ?? '';
  const publicUrlOption = options.publicUrl ?? process.env.PUBLIC_URL ?? '';
  const crumb = 'emulator-crumb';
  const state = {
    deliveryMode,
    mode: parseMode(options.mode ?? process.env.MODE ?? (deliveryMode === 'polling' ? 'sequence' : 'success')),
    autoCompleteMs: nonnegativeInteger(options.autoCompleteMs ?? process.env.AUTO_COMPLETE_MS ?? 1000, 'AUTO_COMPLETE_MS'),
    queue: new Map(),
    builds: new Map(),
    requests: [],
    callbackAttempts: [],
    nextNumber: 1,
  };
  let baseUrl = '';
  const timers = new Set();

  function schedule(fn, delay) {
    const timer = setTimeout(() => {
      timers.delete(timer);
      fn();
    }, delay);
    timers.add(timer);
  }

  function publicState() {
    return {
      jobPath,
      jobUrl: `${baseUrl}${path}/`,
      deliveryMode: state.deliveryMode,
      mode: state.mode,
      autoCompleteMs: state.autoCompleteMs,
      queue: [...state.queue.values()].map(({ id, buildNumber }) => ({ id, buildNumber })),
      builds: [...state.builds.values()].map(({ number, building, result, plannedResult, params, requestLog }) => ({
        number, building, result, plannedResult, requestLog,
        params: Object.fromEntries([...params].filter(([key]) => !key.includes('TOKEN'))),
      })),
      requests: state.requests,
      callbackAttempts: state.callbackAttempts,
    };
  }

  async function postCallback(build) {
    if (state.deliveryMode !== 'callback') return;
    const { gateId, url } = build.callback;
    if (!url) {
      state.callbackAttempts.push({ buildNumber: build.number, status: null,
        error: `Missing callback URL parameter ${callbackUrlParameter} in ${callbackUrlIn}` });
      return;
    }
    const record = { buildNumber: build.number, status: null, error: null };
    state.callbackAttempts.push(record);
    if (!callbackToken) {
      record.error = 'HGSDLC_CALLBACK_TOKEN is not configured';
      return;
    }
    try {
      const response = await fetch(url, {
        method: 'POST',
        headers: {
          Authorization: `Bearer ${callbackToken}`,
          'Content-Type': 'application/json',
          'X-HGSDLC-Event-Id': `jenkins-emulator#${build.number}:completed`,
        },
        body: JSON.stringify({
          status: build.result === 'SUCCESS' ? 'success' : 'failure',
          details: {
            gate_id: gateId,
            jenkins_result: build.result,
            build_number: build.number,
            build_url: `${baseUrl}${path}/${build.number}/`,
          },
        }),
        signal: AbortSignal.timeout(10_000),
      });
      record.status = response.status;
    } catch (error) {
      record.error = error.message;
    }
  }

  function complete(build, result = build.plannedResult) {
    if (!build || !build.building) return false;
    build.building = false;
    build.result = result;
    void postCallback(build);
    return true;
  }

  const server = http.createServer(async (req, res) => {
    try {
      const url = new URL(req.url, baseUrl);
      const pathname = url.pathname.replace(/\/$/, '') || '/';
      const method = req.method;
      const admin = pathname.startsWith('/__admin/');

      if (admin && adminToken && req.headers['x-admin-token'] !== adminToken) {
        return send(res, 401, { error: 'admin token required' });
      }
      if (admin && method === 'GET' && pathname === '/__admin/state') {
        return send(res, 200, publicState());
      }
      if (admin && method === 'POST' && pathname === '/__admin/config') {
        const config = JSON.parse(await readBody(req));
        if (!config || typeof config !== 'object' || Array.isArray(config)) {
          return send(res, 400, { error: 'expected a JSON object' });
        }
        if (config.mode !== undefined) {
          state.mode = parseMode(config.mode);
        }
        if (config.autoCompleteMs !== undefined) {
          state.autoCompleteMs = nonnegativeInteger(config.autoCompleteMs, 'autoCompleteMs');
        }
        return send(res, 200, { mode: state.mode, autoCompleteMs: state.autoCompleteMs });
      }
      const completeMatch = /^\/__admin\/builds\/(\d+)\/complete$/.exec(pathname);
      if (admin && method === 'POST' && completeMatch) {
        const payload = JSON.parse((await readBody(req)) || '{}');
        if (!payload || typeof payload !== 'object' || Array.isArray(payload)) {
          return send(res, 400, { error: 'expected a JSON object' });
        }
        const build = state.builds.get(Number(completeMatch[1]));
        if (!build) return send(res, 404, { error: 'build not found' });
        const result = payload.mode === undefined
          ? build.plannedResult
          : parseResultMode(payload.mode);
        if (!complete(build, result)) return send(res, 409, { error: 'build already complete' });
        return send(res, 200, { number: build.number, result: build.result });
      }
      if (admin) return send(res, 404, { error: 'unknown admin endpoint' });

      state.requests.push({ method, path: `${pathname}${url.search}` });
      if (username || token) {
        const expected = `Basic ${Buffer.from(`${username}:${token}`).toString('base64')}`;
        if (req.headers.authorization !== expected) {
          return send(res, 401, { error: 'invalid Jenkins credentials' });
        }
      }
      if (method === 'GET' && pathname === '/crumbIssuer/api/json') {
        return send(res, 200, { crumbRequestField: 'Jenkins-Crumb', crumb });
      }
      if (method === 'GET' && pathname === `${path}/api/json`) {
        return send(res, 200, { name: jobPath.split('/').at(-1), buildable: true, url: `${baseUrl}${path}/` });
      }
      if (method === 'POST' && pathname === `${path}/buildWithParameters`) {
        if (process.env.REQUIRE_CRUMB === 'true' && req.headers['jenkins-crumb'] !== crumb) {
          return send(res, 403, { error: 'missing or invalid Jenkins crumb' });
        }
        const params = new URLSearchParams(await readBody(req));
        const number = state.nextNumber++;
        const requestLog = formatRequestParameters(params, Object.entries(req.headers), url.searchParams);
        console.log(`[Jenkins emulator] Build #${number}: received request parameters\n${requestLog}`);
        const callbackUrl = callbackUrlIn === 'header' ? req.headers[callbackUrlParameter.toLowerCase()]
          : (callbackUrlIn === 'query' ? url.searchParams : params).get(callbackUrlParameter);
        let gateId = params.get('HGSDLC_GATE_ID');
        if (!gateId && callbackUrl) {
          try {
            const match = /\/api\/external-gates\/callback\/[^/]+\/([^/]+)$/.exec(new URL(callbackUrl).pathname);
            gateId = match?.[1] ?? null;
          } catch { /* Invalid callback URLs are reported by postCallback. */ }
        }
        const plannedResult = state.mode === 'sequence'
          ? (number === 1 ? 'FAILURE' : 'SUCCESS')
          : state.mode.toUpperCase();
        const build = {
          number, building: true, result: null, plannedResult, params, requestLog,
          callback: { gateId, url: callbackUrl },
        };
        state.queue.set(number, { id: number, buildNumber: number });
        state.builds.set(number, build);
        if (state.autoCompleteMs > 0) {
          schedule(() => complete(build), state.autoCompleteMs);
        }
        return send(res, 201, '', { Location: `${baseUrl}/queue/item/${number}/` });
      }
      const queueMatch = /^\/queue\/item\/(\d+)\/api\/json$/.exec(pathname);
      if (method === 'GET' && queueMatch) {
        const item = state.queue.get(Number(queueMatch[1]));
        if (!item) return send(res, 404, { error: 'queue item not found' });
        return send(res, 200, {
          id: item.id, cancelled: false, why: null,
          executable: { number: item.buildNumber, url: `${baseUrl}${path}/${item.buildNumber}/` },
        });
      }
      const escapedPath = path.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
      const buildMatch = new RegExp(`^${escapedPath}/(\\d+)/(api/json|artifact/hgsdlc-gate-result\\.json|testReport/api/json|logText/progressiveText)$`).exec(pathname);
      if (method === 'GET' && buildMatch) {
        const build = state.builds.get(Number(buildMatch[1]));
        if (!build) return send(res, 404, { error: 'build not found' });
        if (buildMatch[2] === 'api/json') {
          return send(res, 200, {
            number: build.number, building: build.building, result: build.result,
            url: `${baseUrl}${path}/${build.number}/`,
          });
        }
        if (buildMatch[2] === 'artifact/hgsdlc-gate-result.json') {
          return send(res, 404, { error: 'no gate artifact' });
        }
        if (buildMatch[2] === 'testReport/api/json') {
          return send(res, 200, {
            failCount: build.result === 'FAILURE' ? 1 : 0,
            passCount: build.result === 'SUCCESS' ? 1 : 0,
            skipCount: 0,
            suites: build.result === 'FAILURE'
              ? [{ cases: [{ className: 'EmulatorTest', name: 'simulatedFailure', status: 'FAILED', errorDetails: 'Simulated test failure' }] }]
              : build.result === 'SUCCESS'
                ? [{ cases: [{ className: 'EmulatorTest', name: 'simulatedSuccess', status: 'PASSED' }] }]
                : [],
          });
        }
        return send(res, 200, `${build.requestLog}\n` + (build.result === 'SUCCESS'
          ? '[INFO] Simulated build succeeded\n'
          : `[ERROR] Simulated build result: ${build.result ?? 'IN_PROGRESS'}\n`));
      }
      return send(res, 404, { error: 'not found' });
    } catch (error) {
      send(res, error instanceof SyntaxError || /must be|too large/.test(error.message) ? 400 : 500,
        { error: error.message });
    }
  });

  return {
    server,
    state: publicState,
    async start() {
      await new Promise((resolve, reject) => {
        server.once('error', reject);
        server.listen(port, host, resolve);
      });
      const address = server.address();
      baseUrl = (publicUrlOption || `http://${host === '0.0.0.0' ? '127.0.0.1' : host}:${address.port}`).replace(/\/$/, '');
      return baseUrl;
    },
    async stop() {
      for (const timer of timers) clearTimeout(timer);
      timers.clear();
      await new Promise((resolve) => server.close(resolve));
    },
  };
}

if (process.argv[1] && import.meta.url === new URL(`file://${process.argv[1]}`).href) {
  const emulator = createEmulator();
  emulator.start().then((baseUrl) => {
    console.log(`Jenkins emulator: ${baseUrl}`);
    console.log(`Job: ${emulator.state().jobUrl}`);
    console.log(`Admin: ${baseUrl}/__admin/state`);
  }).catch((error) => {
    console.error(error.message);
    process.exitCode = 1;
  });
}
