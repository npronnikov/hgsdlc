import { test, elapsedTestTime } from '../fixtures/assistant-test';

const BODY_LIMIT = 2000;

/** Keep console diagnostics useful without dumping credentials or entire pages. */
export function diagnosticBody(body: string): string {
  let safe = body;
  try {
    safe = JSON.stringify(JSON.parse(body), (key, value) =>
      /token|password|authorization|cookie/i.test(key) ? '[redacted]' : value,
    );
  } catch {
    // Non-JSON errors (including proxy HTML) are still useful, but bounded.
  }
  return safe.length > BODY_LIMIT ? `${safe.slice(0, BODY_LIMIT)}… [truncated]` : safe;
}

/** A single turn budget, capped below the enclosing test's deadline. */
export class GateCheck {
  stage = 'prepare';
  status?: number;
  body?: string;
  private readonly deadline: number;

  constructor(readonly endpoint: string, timeoutMs: number) {
    const info = test.info();
    const testRemaining = info.timeout === 0
      ? Infinity
      : info.timeout - elapsedTestTime() - 750;
    this.deadline = Date.now() + Math.max(1, Math.min(timeoutMs, testRemaining));
  }

  remaining(): number {
    return Math.max(1, this.deadline - Date.now());
  }

  async within<T>(operation: Promise<T>): Promise<T> {
    let timer: ReturnType<typeof setTimeout> | undefined;
    try {
      return await Promise.race([
        operation,
        new Promise<never>((_, reject) => {
          timer = setTimeout(() => reject(new Error('deadline exceeded')), this.remaining());
        }),
      ]);
    } finally {
      clearTimeout(timer);
    }
  }

  error(reason: string): Error {
    return new Error(
      `[gate-ask:${this.stage}] ${this.endpoint}` +
      (this.status === undefined ? '' : ` HTTP ${this.status}`) +
      `: ${reason}` +
      (this.body === undefined ? '' : `; body=${diagnosticBody(this.body)}`),
    );
  }

  async readData(response: { status(): number; text(): Promise<string> }): Promise<unknown> {
    this.status = response.status();
    this.body = await this.within(response.text());
    if (this.status < 200 || this.status >= 300) throw new Error('unsuccessful HTTP response');
    let payload;
    try {
      payload = JSON.parse(this.body);
    } catch {
      throw new Error('invalid JSON response');
    }
    if (!payload || typeof payload !== 'object' || payload.status !== 'ok' || !('data' in payload)) {
      throw new Error('invalid API success envelope');
    }
    return payload.data;
  }
}

/** Used by the real scenario and controlled negative history checks. */
export async function verifyGateHistory(
  response: { status(): number; text(): Promise<string> },
  gateId: string,
  question: string,
  answer: string,
): Promise<void> {
  const check = new GateCheck(`GET /api/gates/${gateId}/chat`, 10000);
  check.stage = 'history';
  try {
    const data = await check.readData(response);
    if (!Array.isArray(data) || data.some((m) =>
      !m || typeof m.role !== 'string' || typeof m.content !== 'string',
    )) throw new Error('invalid history message list');
    const userIndex = data.findIndex((m) => m.role === 'user' && m.content.trim() === question.trim());
    if (userIndex < 0) throw new Error('current question is missing from history');
    const reply = data[userIndex + 1];
    if (!answer.trim() || reply?.role !== 'agent' || reply.content.trim() !== answer.trim()) {
      throw new Error('current answer is missing or differs in history');
    }
  } catch (error) {
    throw check.error(error instanceof Error ? error.message : String(error));
  }
}
