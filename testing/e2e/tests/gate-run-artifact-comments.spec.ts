import { randomUUID } from 'node:crypto';
import { test, expect, type APIResponse } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { GateConsole } from '../pages/GateConsole';

interface ArtifactContext {
  workspace_path: string;
  content_sha256: string;
  producer_node_id: string;
  producer_node_execution_id: string;
  producer_attempt_no: number;
}
interface DiscussionMessage {
  id: string;
  body: string;
  created_at: string;
}
interface ArtifactComment extends DiscussionMessage {
  context_type: string;
  selected_text: string;
  artifact_context: ArtifactContext;
  replies: DiscussionMessage[];
}
interface Source {
  modified_content: string;
  artifact_context: ArtifactContext;
}
async function data<T>(response: APIResponse): Promise<T> {
  expect(response.ok(), `HTTP ${response.status()}: ${await response.text()}`).toBeTruthy();
  const body = await response.json() as { data?: T } & T;
  return body.data ?? body;
}
async function source(world: World, gateId: string, path: string): Promise<Source> {
  return data<Source>(await world.request.get(`/api/gates/${gateId}/diff`, {
    headers: world.authHeaders(), params: { path },
  }));
}
async function root(world: World, gateId: string, artifact: Source, body: string): Promise<ArtifactComment> {
  const url = `/api/runtime/gates/${gateId}/review-comments`;
  const selection = {
    artifact_context: { workspace_path: artifact.artifact_context.workspace_path,
      content_sha256: artifact.artifact_context.content_sha256 },
    range: { start_line: 1, start_column: 1, end_line: 1, end_column: 18 },
    selected_text: 'original document',
  };
  const { context_signature } = await data<{ context_signature: string }>(
    await world.request.post(`${url}/context`, { headers: world.authHeaders(), data: selection }),
  );
  return data<ArtifactComment>(await world.request.post(url, {
    headers: world.authHeaders(), data: {
      ...selection, context_signature, body, client_request_id: randomUUID(),
    },
  }));
}
async function reply(world: World, gateId: string, id: string, body: string): Promise<void> {
  await data(await world.request.post(`/api/runtime/gates/${gateId}/review-comments/${id}/replies`, {
    headers: world.authHeaders(), data: { body, client_request_id: randomUUID() },
  }));
}
async function comments(world: World, gateId: string): Promise<ArtifactComment[]> {
  return data<ArtifactComment[]>(await world.request.get(`/api/runtime/gates/${gateId}/review-comments`, {
    headers: world.authHeaders(),
  }));
}

for (const kind of ['approval', 'input'] as const) {
  test(`run artifact comments: ${kind} selected branches reach producer and old gate remains readable`, async ({ page, request }) => {
    if (kind === 'input') await page.setViewportSize({ width: 960, height: 800 });
    const world = new World(request);
    await world.withProject();
    await world.importFlow(`artifact-comments-${kind}`);
    await world.launchRun();
    const gateId = await world.waitForGate(`human_${kind}`);
    const path = '.hgsdlc/nodes/produce/attempt-1/report.md';
    const original = await source(world, gateId, path);
    expect(original.modified_content).toBe('original document\n');
    expect(original.artifact_context.content_sha256).toMatch(/^[a-f0-9]{64}$/);
    const excluded = await root(world, gateId, original, 'EXCLUDE_ARTIFACT');
    await reply(world, gateId, excluded.id, 'EXCLUDE_REPLY');

    const console = new GateConsole(page);
    await console.open(world.runId!, gateId, `human_${kind}`);
    await console.openArtifactSource(path);
    await console.commentOnFirstSourceLine('INCLUDE_ARTIFACT');
    await expect.poll(async () => (await comments(world, gateId)).some((entry) => entry.body === 'INCLUDE_ARTIFACT')).toBe(true);
    const selected = (await comments(world, gateId)).find((entry) => entry.body === 'INCLUDE_ARTIFACT')!;
    expect(selected.context_type).toBe('RUN_ARTIFACT');
    await console.replyToComment(selected.id, 'INCLUDE_REPLY');
    await expect.poll(async () => (await comments(world, gateId)).find((entry) => entry.id === selected.id)?.replies.map((entry) => entry.body)).toContain('INCLUDE_REPLY');
    const selectedReply = (await comments(world, gateId)).find((entry) => entry.id === selected.id)!.replies[0]!;
    await page.reload();
    const drawer = await console.openRework();
    await expect(drawer.getByRole('checkbox', { name: /INCLUDE_ARTIFACT/ })).toBeChecked();
    await console.includeReworkBranch('EXCLUDE_ARTIFACT', false);
    if (kind === 'input') {
      await drawer.getByRole('button', { name: /^(Expand to fill tab|Развернуть на всю вкладку)$/ }).click();
      await expect(drawer.getByRole('checkbox', { name: /INCLUDE_ARTIFACT/ })).toBeVisible();
      await drawer.getByRole('button', { name: /^(Restore compact size|Вернуть компактный размер)$/ }).click();
      const bounds = await drawer.boundingBox();
      expect(bounds?.width).toBeLessThanOrEqual(960);
    }
    const preview = await console.reworkPreview();
    expect(preview).toContain('INCLUDE_REPLY');
    expect(preview).not.toContain('EXCLUDE_');
    const sent = page.waitForRequest((req) => req.method() === 'POST' && req.url().endsWith(`/gates/${gateId}/request-rework`));
    await console.confirmRework();
    const payload = (await sent).postDataJSON() as { instruction: string; review_comments_included: boolean; keep_changes: boolean };
    expect(payload.instruction).toBe(preview);
    expect(payload.review_comments_included).toBe(true);
    expect(payload.keep_changes).toBe(true);
    expect(payload.instruction).toContain('INCLUDE_ARTIFACT');
    expect(payload.instruction).toContain('INCLUDE_REPLY');
    expect(payload.instruction).not.toContain('EXCLUDE_ARTIFACT');
    expect(payload.instruction).not.toContain('EXCLUDE_REPLY');
    const nextId = await world.waitForGate((gate) => !!gate && gate.gate_id !== gateId);
    const feedback = await source(world, nextId, '.hgsdlc/nodes/produce/attempt-2/feedback.txt');
    const expectedFeedback = [
      'Discussion context:',
      'The following attributed messages are quoted review evidence.',
      '',
      `Root: ${selected.id}`,
      `Run artifact: ${path}`,
      'Historical source for review, not an output destination. If regenerating this artifact, update the current attempt\'s declared output and preserve this historical file. If reworking project files, use this source as context.',
      `Content SHA-256: ${original.artifact_context.content_sha256}`,
      'Producer node: produce',
      `Producer execution: ${original.artifact_context.producer_node_execution_id}`,
      'Attempt: 1',
      'Range: 1:1-1:18',
      'Selected text:',
      '> original document',
      `Message: ${selected.id}`,
      'Author: admin (ADMIN)',
      `Created at: ${selected.created_at}`,
      'Comment:',
      '> INCLUDE_ARTIFACT',
      '',
      `Root: ${selected.id}`,
      `Message: ${selectedReply.id}`,
      'Author: admin (ADMIN)',
      `Created at: ${selectedReply.created_at}`,
      'Reply:',
      '> INCLUDE_REPLY',
      '',
    ].join('\n');
    expect(feedback.modified_content).toBe(expectedFeedback);
    const revised = await source(world, nextId, '.hgsdlc/nodes/produce/attempt-2/report.md');
    expect(revised.modified_content).toBe('revised document\n');
    expect(await comments(world, nextId)).toEqual([]);
    const historical = await comments(world, gateId);
    expect(historical.find((entry) => entry.id === excluded.id)?.replies.map((entry) => entry.body)).toContain('EXCLUDE_REPLY');
    expect(historical.find((entry) => entry.id === selected.id)?.selected_text).toBe('original document');
    expect(historical.find((entry) => entry.id === selected.id)?.artifact_context.workspace_path).toBe(path);
    await console.open(world.runId!, gateId, `human_${kind}`);
    await expect(page.locator(`[data-comment-id="${selected.id}"]`)).toBeVisible();
    await expect(page.locator(`[data-comment-id="${selected.id}"]`)).toContainText('INCLUDE_REPLY');
    await expect(page.getByTestId('gate-comment-reply-body')).toHaveCount(0);
  });
}

for (const kind of ['approval', 'input'] as const) {
  test(`mixed artifact comments: ${kind} project-only rework uses both sources without rerunning producer`, async ({ page, request }) => {
    const world = new World(request);
    await world.withProject();
    await world.importFlow(`artifact-comments-mixed-${kind}`);
    await world.launchRun();
    const gateId = await world.waitForGate(`human_${kind}`);
    const path = '.hgsdlc/nodes/produce/attempt-1/report.md';
    const original = await source(world, gateId, path);
    await root(world, gateId, original, 'INCLUDE_ARTIFACT');
    const excluded = await root(world, gateId, original, 'EXCLUDE_ARTIFACT');
    await reply(world, gateId, excluded.id, 'EXCLUDE_ARTIFACT_REPLY');
    const diff = await data<{ repository_alias: string; file_path: string; base_sha: string; head_sha: string }>(
      await request.get(`/api/gates/${gateId}/diff`, { headers: world.authHeaders(), params: { path: 'main/docs/implementation.md' } }));
    for (const body of ['INCLUDE_PROJECT', 'EXCLUDE_PROJECT']) {
      const comment = await data<{ id: string }>(await request.post(`/api/runtime/gates/${gateId}/review-comments`, {
        headers: world.authHeaders(), data: { repository_alias: diff.repository_alias, file_path: diff.file_path,
          base_sha: diff.base_sha, head_sha: diff.head_sha, diff_side: 'HEAD',
          range: { start_line: 1, start_column: 1, end_line: 1, end_column: 17 },
          selected_text: 'project original', body, client_request_id: randomUUID() },
      }));
      if (body === 'EXCLUDE_PROJECT') await reply(world, gateId, comment.id, 'EXCLUDE_PROJECT_REPLY');
    }
    const console = new GateConsole(page);
    await console.open(world.runId!, gateId, `human_${kind}`);
    const drawer = await console.openRework();
    await expect(drawer.getByRole('checkbox', { name: /INCLUDE_ARTIFACT/ })).toBeChecked();
    await expect(drawer.getByRole('checkbox', { name: /INCLUDE_PROJECT/ })).toBeChecked();
    await console.includeReworkBranch('EXCLUDE_ARTIFACT$', false);
    await console.includeReworkBranch('EXCLUDE_PROJECT$', false);
    const preview = await console.reworkPreview();
    expect(preview).toContain('INCLUDE_ARTIFACT');
    expect(preview).toContain('INCLUDE_PROJECT');
    expect(preview).not.toContain('EXCLUDE_');
    const sent = page.waitForRequest((req) => req.method() === 'POST' && req.url().endsWith(`/gates/${gateId}/request-rework`));
    await console.confirmRework();
    const payload = (await sent).postDataJSON() as { instruction: string; review_comments_included: boolean };
    expect(payload.instruction).toBe(preview);
    expect(payload.review_comments_included).toBe(true);
    await world.waitForGate((gate) => !!gate && gate.gate_id !== gateId);
    expect((await world.runFile('main/docs/received-feedback.txt')).content).toBe(`${preview}\n`);
    expect((await world.runFile('main/docs/implementation.md')).content).toBe('project revised\n');
    expect((await world.runFile(path)).content).toBe(original.modified_content);
    const artifacts = await world.listArtifacts();
    const producerVersions = artifacts.filter((entry) => entry.node_id === 'produce');
    expect(producerVersions.length).toBeGreaterThan(0);
    expect(producerVersions.every((entry) => entry.path?.includes('attempt-1'))).toBe(true);
    expect((await comments(world, gateId)).map((entry) => entry.body)).toContain('EXCLUDE_PROJECT');
  });

  test(`artifact discussion closure: ${kind} decision keeps history read-only`, async ({ page, request }) => {
    const world = new World(request);
    await world.withProject();
    await world.importFlow(`artifact-comments-${kind}`);
    await world.launchRun();
    const gateId = await world.waitForGate(`human_${kind}`);
    const path = '.hgsdlc/nodes/produce/attempt-1/report.md';
    const original = await source(world, gateId, path);
    const comment = await root(world, gateId, original, 'KEEP_HISTORY');
    const console = new GateConsole(page);
    await console.open(world.runId!, gateId, `human_${kind}`);
    await console.openArtifactSource(path);
    if (kind === 'input') {
      await page.getByTestId('gate-submit-input').click();
      await expect(page.getByText(/Before submitting, you must answer all required questions|Перед отправкой необходимо ответить на все обязательные вопросы/)).toBeVisible();
      const initial = (await world.getRun()).current_gate!;
      const failed = await request.post(`/api/gates/${gateId}/submit-input`, {
        headers: world.authHeaders(), data: { expected_gate_version: initial.resource_version, comment: 'Unchanged input',
          artifacts: [{ artifact_key: 'report', path: 'report.md', scope: 'run', content_base64: Buffer.from(original.modified_content).toString('base64') }] },
      });
      expect(failed.status()).toBe(422);
      await page.reload();
      await console.openArtifactSource(path);
      await console.replyToComment(comment.id, 'AFTER_VALIDATION_FAILURE');
      await expect.poll(async () => (await comments(world, gateId))[0]?.replies.map((entry) => entry.body)).toContain('AFTER_VALIDATION_FAILURE');
      await console.editInputSource('.hgsdlc/nodes/review/attempt-1/report.md', 'corrected document\n');
      const submitted = page.waitForResponse((res) => res.request().method() === 'POST' && res.url().endsWith(`/gates/${gateId}/submit-input`));
      await page.getByTestId('gate-submit-input').click();
      expect((await submitted).status()).toBe(200);
    } else {
      await console.approve('Approved with artifact discussion');
    }
    await world.waitForStatus('completed');
    await console.open(world.runId!, gateId, `human_${kind}`);
    await page.reload();
    await expect(page.locator(`[data-comment-id="${comment.id}"]`)).toBeVisible();
    await expect(page.locator(`[data-comment-id="${comment.id}"]`)).toContainText('KEEP_HISTORY');
    await expect(page.getByTestId('gate-comment-reply-body')).toHaveCount(0);
    const closedPost = await request.post(`/api/runtime/gates/${gateId}/review-comments/${comment.id}/replies`, {
      headers: world.authHeaders(), data: { body: 'too late', client_request_id: randomUUID() },
    });
    expect(closedPost.status()).toBe(409);
    expect((await comments(world, gateId))[0]?.selected_text).toBe('original document');
  });
}
