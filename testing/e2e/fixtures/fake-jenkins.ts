/**
 * FakeJenkins — локальный HTTP-сервер, имитирующий протокол Jenkins для внешнего
 * гейта: trigger 201+Location, queue→build поллинг, evidence-эндпоинты.
 * Несколько инстансов (разные порты/пути job) позволяют проверять, КАКОЙ
 * адаптер реально получил триггер.
 */
import http from 'node:http';
import { AddressInfo } from 'node:net';

interface FakeJenkinsScript {
  /** Результат build по номеру попытки gate-триггера (1-based). */
  resultForAttempt: (attempt: number) => 'SUCCESS' | 'FAILURE';
}

export class FakeJenkins {
  readonly server: http.Server;
  url: string;
  private queueCounter = 0;
  private attemptCounter = 0;
  private readonly script: FakeJenkinsScript;
  private readonly requests: { method: string; url: string; auth?: string; body?: string; headers: http.IncomingHttpHeaders }[] = [];

  private constructor(script: FakeJenkinsScript) {
    this.script = script;
    this.server = http.createServer((req, res) => this.handle(req, res));
    this.url = ''; // заполняется в start() после 'listening'
  }

  /** Порт известен только после 'listening' — поэтому асинхронная фабрика. */
  static async start(script: FakeJenkinsScript): Promise<FakeJenkins> {
    const jenkins = new FakeJenkins(script);
    await new Promise<void>((resolve, reject) => {
      jenkins.server.once('error', reject);
      jenkins.server.listen(0, '127.0.0.1', () => {
        const address = jenkins.server.address() as AddressInfo;
        jenkins.url = `http://127.0.0.1:${address.port}`;
        resolve();
      });
    });
    return jenkins;
  }

  async stop(): Promise<void> {
    await new Promise<void>((resolve) => this.server.close(() => resolve()));
  }

  recordedRequests(): { method: string; url: string; auth?: string; body?: string; headers: http.IncomingHttpHeaders }[] {
    return this.requests;
  }

  private handle(req: http.IncomingMessage, res: http.ServerResponse): void {
    const url = req.url ?? '';
    const pathname = new URL(url, 'http://localhost').pathname;
    const auth = req.headers.authorization;
    let body = '';
    req.on('data', (chunk) => { body += String(chunk); });
    req.on('end', () => {
      this.requests.push({ method: req.method ?? 'GET', url, auth, body, headers: { ...req.headers } });
      const send = (status: number, payload: unknown, headers: Record<string, string> = {}): void => {
        const text = typeof payload === 'string' ? payload : JSON.stringify(payload);
        res.writeHead(status, { 'Content-Type': 'application/json', ...headers });
        res.end(text);
      };

      // 1. Trigger
      if (req.method === 'POST' && pathname.endsWith('/buildWithParameters')) {
        this.queueCounter += 1;
        this.attemptCounter += 1;
        send(201, '', { Location: `${this.url}/queue/item/${this.queueCounter}/` });
        return;
      }
      // 2. Queue poll → сразу executable (без реального ожидания очереди)
      const queueMatch = /^\/queue\/item\/(\d+)\/api\/json$/.exec(pathname);
      if (req.method === 'GET' && queueMatch) {
        const build = 1000 + this.queueCounter;
        send(200, {
          id: Number(queueMatch[1]),
          cancelled: false,
          why: null,
          executable: { number: build, url: `${this.url}/job/e2e/job/gate-job/${build}/` },
        });
        return;
      }
      // 3. Build poll → терминальный результат по сценарию
      const buildMatch = /\/job\/e2e\/job\/gate-job\/(\d+)\/api\/json/.exec(pathname);
      if (req.method === 'GET' && buildMatch) {
        const result = this.script.resultForAttempt(this.attemptCounter);
        send(200, {
          number: Number(buildMatch[1]),
          building: false,
          result,
          url: `${this.url}/job/e2e/job/gate-job/${buildMatch[1]}/`,
        });
        return;
      }
      // 4. Evidence: контрактный artifact и test report отсутствуют, console есть
      if (url.includes('hgsdlc-gate-result.json') || url.includes('testReport')) {
        send(404, '');
        return;
      }
      if (url.includes('logText/progressiveText')) {
        send(200, '[ERROR] 3 tests failed\n[INFO] build finished\n', {});
        return;
      }
      send(404, '');
    });
  }
}


