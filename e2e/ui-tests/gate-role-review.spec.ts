import { expect, test, type Page } from '@playwright/test';
import { readdirSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { activeReviewFixture, reviewFixture } from '../../frontend/src/domains/runtime/gate/testing/reviewFixtures';
import type { GateReview } from '../../frontend/src/domains/runtime/gate/model/reviewTypes';
import { PERMISSION_KEYS } from '../../frontend/src/shared/auth/types';

type Payload = Record<string, any>;
const monaco = fileURLToPath(new URL('../../frontend/node_modules/monaco-editor/min/vs/', import.meta.url));
const assets = readdirSync(path.join(monaco, 'assets'));
const workers = Object.fromEntries(['editor', 'ts', 'json', 'css', 'html'].map(label => [label,
  assets.find(name => name.startsWith(`${label}.worker-`) && name.endsWith('.js'))!]));
const baseSha = 'a'.repeat(40), headSha = 'b'.repeat(40);
const commentId = 'de23a232-0805-4455-9261-ab3b16590123';

function thread(id: string, file = 'review', overrides: Payload = {}): Payload {
  return { id, gate_id: 'gate-1', review_cycle_id: 'cycle-1', author_user_id: 'developer', author_username: 'developer',
    author_role: 'DEV', created_at: '2026-10-08T10:02:00Z', context_type: 'CODE', repository_alias: 'main', file_path: `src/${file}.ts`,
    diff_side: 'HEAD', base_sha: baseSha, head_sha: headSha, range: { start_line: 1, start_column: 1, end_line: 1, end_column: 17 },
    selected_text: `const ${file === 'other' ? 'other' : 'total'} = 2;`, body: `Discussion ${id}`, client_request_id: `root-${id}`,
    replies: [{ id: `accepted-${id}`, gate_id: 'gate-1', root_comment_id: id, author_user_id: 'analyst',
      author_username: 'analyst', author_role: 'SA', body: `Persisted reply ${id}`, created_at: '2026-10-08T10:02:30Z',
      client_request_id: `existing-${id}` }], ...overrides };
}
function generalThread(id = 'general'): Payload {
  return thread(id, 'review', { context_type: 'GENERAL', repository_alias: null, file_path: null, diff_side: null,
    base_sha: null, head_sha: null, range: null, selected_text: null, body: 'General discussion remains outside code review' });
}

/** Real React/Monaco with local immutable HTTP fixtures; works on any configured app origin. */
async function prepare(page: Page, initial: GateReview, language: 'ru' | 'en' = 'en', compact = false,
  initialComments: Payload[] = [], initialCode: { original: string; modified: string } | null = null) {
  const model = { state: initial, comments: initialComments, requests: [] as Payload[], rootKeys: [] as string[],
    rootReceipts: new Map<string, Payload>(), failPost: false, loseRootResponseOnce: false, failReply: false,
    replies: [] as Payload[], decisions: [] as Payload[], commands: [] as Payload[], diffs: [] as string[],
    failRead: '' as '' | 'review' | 'comments', reads: [] as string[], displayNames: new Map<string, string>(),
    code: initialCode,
    changes: ['review', 'other'].map(file => ({ path: `src/${file}.ts`, repo_alias: 'main', workspace_path: `main/src/${file}.ts`,
      status: 'modified', added: 1, removed: 1, is_binary: false })) };
  const errors: string[] = [];
  page.on('pageerror', error => errors.push(error.message));
  const projectAuthor = (message: Payload): Payload => ({ ...message,
    ...(model.displayNames.has(message.author_user_id) ? { author_display_name: model.displayNames.get(message.author_user_id) } : {}),
    ...(Array.isArray(message.replies) ? { replies: message.replies.map(projectAuthor) } : {}) });
  await page.addInitScript(({ locale, workerFiles }) => {
    localStorage.setItem('authToken', 'local-role-review-browser-fixture');
    localStorage.setItem('hg-i18n-lang', locale);
    (window as any).MonacoEnvironment = { getWorkerUrl: (_moduleId: string, label: string) => {
      const worker = ['typescript', 'javascript'].includes(label) ? 'ts' : ['json', 'css', 'html'].includes(label) ? label : 'editor';
      return location.origin + '/__role_review_monaco__/assets/' + workerFiles[worker];
    } };
  }, { locale: language, workerFiles: workers });
  // Fulfill raw local assets, including CSS and workers, without Vite CSS module transformation or a CDN dependency.
  await page.context().route(/(?:https:\/\/cdn\.jsdelivr\.net\/npm\/monaco-editor@[^/]+\/min\/vs\/|\/__role_review_monaco__\/)/, route => {
    const pathname = new URL(route.request().url()).pathname;
    const relative = pathname.includes('/min/vs/') ? pathname.split('/min/vs/')[1] : pathname.split('/__role_review_monaco__/')[1];
    return route.fulfill({ path: path.join(monaco, relative) });
  });
  await page.route(/^https?:\/\/[^/]+\/api\//, async route => {
    const url = new URL(route.request().url()), endpoint = url.pathname.replace(/^\/api/, '');
    const state = model.state, closed = ['APPROVED', 'REWORK_REQUESTED', 'CANCELLED'].includes(state.phase);
    const gate = { gate_id: 'gate-1', gate_kind: 'human_approval', status: state.phase.toLowerCase(),
      assignee_role: 'PRODUCT_OWNER', node_id: 'review', resource_version: state.gate_version,
      payload: { human_approval_contract: 'role_review_v1', rework_discard_available: true, reviewers: ['QA', 'SA'] } };
    let data: any = [];
    if (endpoint === '/auth/me') data = { id: 'viewer', username: 'browser-reviewer', roles: ['QA'], team_id: 'team-1',
      permissions: Object.fromEntries(PERMISSION_KEYS.map(key => [key,
        ['catalog_view', 'run_console', 'run_list', 'project_create', 'project_settings_edit'].includes(key)])) };
    else if (endpoint === '/runs/run-1') data = { run_id: 'run-1', status: closed ? 'completed' : 'waiting_gate',
      current_gate: closed ? null : gate, current_node_id: closed ? 'done' : 'review', ai_session_mode: 'isolated_attempt_sessions',
      flow_canonical_name: 'role-review@1.0', feature_request: 'Role review acceptance (mock API)', project_name: 'Local browser fixture' };
    else if (endpoint.endsWith('/audit/count')) data = { count: 0 };
    else if (endpoint === '/runs/run-1/gates') data = [gate];
    else if (endpoint.endsWith('/start-review') || endpoint.endsWith('/request-rework') || endpoint.endsWith('/approve')) {
      const body = route.request().postDataJSON();
      model.commands.push({ endpoint, body, key: route.request().headers()['idempotency-key'] });
      if (endpoint.endsWith('/start-review')) {
        model.state = activeReviewFixture({ initial_verdict: body.initial_verdict,
          initial_decision_payload: { comment: body.comment, ...body.rework } });
        model.state.cycle!.initial_verdict = body.initial_verdict;
        model.state.cycle!.initial_decision_payload = model.state.initial_decision_payload!;
        data = model.state;
      } else {
        model.state = { ...state, phase: endpoint.endsWith('/approve') ? 'APPROVED' : 'REWORK_REQUESTED' };
        data = { status: model.state.phase.toLowerCase() };
      }
    } else if (endpoint.endsWith('/review-decision')) {
      const body = route.request().postDataJSON(); model.decisions.push(body);
      model.state = { ...state, slots: state.slots.map((slot, index) => index === 0
        ? { ...slot, status: body.verdict === 'APPROVE' ? 'APPROVED' : 'REWORK_REQUESTED', reviewer_user_id: 'viewer',
          reviewer_username: 'browser-reviewer', decision_comment: body.comment ?? null, version: '5' } : slot), permissions: { ...state.permissions, can_review_decide: false } };
      data = model.state;
    } else if (/\/review-comments\/[^/]+\/replies$/.test(endpoint)) {
      const body = route.request().postDataJSON(), rootId = endpoint.split('/').at(-2)!;
      model.replies.push({ ...body, root_comment_id: rootId, key: route.request().headers()['idempotency-key'] });
      if (model.failReply) return route.fulfill({ status: 503,
        json: { status: 'error', error: { code: 'UNAVAILABLE', message: 'Reply temporarily unavailable' } } });
      const root = model.comments.find(comment => comment.id === rootId)!;
      const replies: Payload[] = root.replies ?? (root.replies = []);
      data = replies.find(reply => reply.client_request_id === body.client_request_id) ?? { ...body,
        id: `reply-${replies.length + 1}`, gate_id: 'gate-1', root_comment_id: rootId, author_user_id: 'viewer',
        author_username: 'browser-reviewer', author_role: 'QA', created_at: '2026-10-08T10:03:00Z' };
      if (!replies.includes(data)) replies.push(data);
    } else if (endpoint.endsWith('/review')) {
      model.reads.push('review');
      if (model.failRead === 'review') return route.fulfill({ status: 503,
        json: { status: 'error', error: { code: 'TEST_UNAVAILABLE', message: 'Review read unavailable' } } });
      data = { ...state, cycle: state.cycle ? { ...state.cycle,
        ...(model.displayNames.has(state.cycle.initiated_by_user_id)
          ? { initiated_by_display_name: model.displayNames.get(state.cycle.initiated_by_user_id) } : {}) } : null,
        slots: state.slots.map(slot => ({ ...slot, ...(slot.reviewer_user_id && model.displayNames.has(slot.reviewer_user_id)
          ? { reviewer_display_name: model.displayNames.get(slot.reviewer_user_id) } : {}) })) };
    } else if (endpoint.endsWith('/review-comments')) {
      if (route.request().method() === 'POST') {
        const body = route.request().postDataJSON(); model.requests.push(body); model.rootKeys.push(route.request().headers()['idempotency-key']);
        const receipt = model.rootReceipts.get(body.client_request_id);
        if (receipt) return route.fulfill({ json: { status: 'ok', data: projectAuthor(receipt) } });
        if (model.failPost || closed) return route.fulfill({ status: 409,
          json: { status: 'error', error: { code: 'CONFLICT', message: closed ? 'Gate is closed' : 'Discussion state changed' } } });
        data = { ...body, context_type: 'CODE', id: model.rootReceipts.size ? `${commentId}-${model.rootReceipts.size + 1}` : commentId,
          gate_id: 'gate-1', review_cycle_id: 'cycle-1', author_user_id: 'viewer', author_username: 'browser-reviewer',
          author_role: 'QA', created_at: '2026-10-08T10:02:00.100000003Z', replies: [] };
        model.rootReceipts.set(body.client_request_id, data); model.comments.push(data);
        model.state = { ...state, comment_summary: { count: model.comments.length, latest_created_at: data.created_at } };
        if (model.loseRootResponseOnce) { model.loseRootResponseOnce = false; return route.abort('failed'); }
      } else {
        model.reads.push('comments');
        if (model.failRead === 'comments') return route.fulfill({ status: 503,
          json: { status: 'error', error: { code: 'TEST_UNAVAILABLE', message: 'Comments read unavailable' } } });
        data = model.comments;
      }
      data = Array.isArray(data) ? data.map(projectAuthor) : projectAuthor(data);
    } else if (endpoint.endsWith('/changes')) data = { git_changes: model.changes,
      git_summary: { files_changed: model.changes.length, added_lines: model.changes.length, removed_lines: model.changes.length, status_label: 'Ready for review' },
      review_base_head_sha: baseSha, review_head_sha: headSha, run_scope_changes: [], focus_file_path: 'main/src/review.ts' };
    else if (endpoint.endsWith('/diff')) {
      model.diffs.push(url.search);
      const requested = url.searchParams.get('path') ?? 'main/src/review.ts';
      const other = requested.includes('other.ts'), repository = requested.startsWith('alt/') ? 'alt' : 'main';
      data = { repository_alias: repository, file_path: other ? 'src/other.ts' : 'src/review.ts', base_sha: baseSha, head_sha: headSha,
        is_working_tree: true, original_content: model.code?.original ?? (other ? 'const other = 1;\n' : 'const total = 1;\n'),
        modified_content: model.code?.modified ?? (other ? 'const other = 2;\n' : 'const total = 2;\n'), patch: '@@ -1 +1 @@\n-const total = 1;\n+const total = 2;\n',
        is_binary: false, too_large: false };
    } else if (endpoint === '/settings/runtime') data = {};
    else if (route.request().method() !== 'GET') throw new Error('Unexpected mutation: ' + endpoint);
    await route.fulfill({ json: { status: 'ok', data } });
  });
  await page.goto(compact ? '/#/run-console?runId=run-1' : '/#/gate-approval?runId=run-1&gateId=gate-1');
  if (compact) await page.getByTestId('run-center-tab-gate').click();
  await expect(page.getByTestId('gate-summary-card')).toBeVisible();
  return { model, errors };
}

async function loadedCode(page: Page, content = 'const total = 2;\n') {
  await expect.poll(() => page.evaluate(value => ((window as any).monaco?.editor.getEditors() ?? []).some((editor: any) =>
    editor.getDomNode()?.isConnected && editor.getModel()?.getValue() === value), content), { timeout: 30000 }).toBe(true);
}
async function openAction(page: Page, name: string) {
  await page.getByRole('button', { name: /^(Actions|Действия)$/ }).click();
  await page.getByRole('menuitem', { name: name === 'Rework' ? 'Send for rework' : name === 'Доработка' ? 'Отправить на доработку' : name, exact: true }).click();
}
async function selectFile(page: Page, file: string) {
  await page.getByRole('region', { name: 'Files', exact: true }).locator(`button[title="${file}"]`).click();
}
async function openCodeComment(page: Page, content = 'const total = 2;\n') {
  await loadedCode(page, content);
  const position = await page.evaluate(value => {
    const editor = (window as any).monaco.editor.getEditors().find((candidate: any) =>
      candidate.getDomNode()?.isConnected && candidate.getModel()?.getValue() === value);
    editor.focus(); editor.setSelection({ startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 17 });
    const rect = editor.getDomNode().getBoundingClientRect(), point = editor.getScrolledVisiblePosition({ lineNumber: 1, column: 5 });
    return { x: rect.left + point.left, y: rect.top + point.top + point.height / 2 };
  }, content);
  await page.mouse.click(position.x, position.y, { button: 'right' });
  await page.getByText('Add review comment', { exact: true }).click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toBeVisible();
  return dialog;
}
async function capture(page: Page, name: string) {
  const output = test.info().outputPath(`${name}.png`);
  await page.screenshot({ path: output, fullPage: true, animations: 'disabled' });
  await test.info().attach(name, { path: output, contentType: 'image/png' });
}
async function noAuxiliaryUi(page: Page) {
  await expect(page.getByRole('button', { name: /^(Files|Discussions)$/ })).toHaveCount(0);
  await expect(page.locator('.gate-discussions-pane, .gate-discussion-resizer, .gate-discussion-composer')).toHaveCount(0);
  await expect(page.getByTestId('gate-general-comment-composer')).toHaveCount(0);
  await expect(page.getByRole('checkbox', { name: 'Viewed', exact: true })).toHaveCount(0);
}

// Status/history and permissions remain covered through the new single Actions menu and participant popover.
test('initial, reviewer, final and closed phases retain permissions and code history', async ({ page }) => {
  const { model, errors } = await prepare(page, reviewFixture({ permissions: { ...reviewFixture().permissions, can_start_review: true } }));
  await noAuxiliaryUi(page); await loadedCode(page);
  await page.getByRole('button', { name: 'Approval participants', exact: true }).click();
  await expect(page.getByRole('img', { name: 'PRODUCT_OWNER: In progress' })).toBeVisible();
  await expect(page.getByRole('img', { name: 'QA: Pending' })).toBeVisible();
  await page.getByRole('button', { name: 'Approval participants', exact: true }).click();
  await openAction(page, 'Approve');
  await expect(page.getByTestId('gate-action-drawer').getByRole('button', { name: 'Send for review', exact: true })).toBeVisible();
  await page.getByRole('dialog').getByRole('button', { name: 'Close', exact: true }).click();
  model.state = activeReviewFixture(); await page.reload();
  await openAction(page, 'Approve');
  await expect(page.getByRole('dialog').getByText('This decision cannot be changed.', { exact: true })).toBeVisible();
  await page.getByRole('dialog').getByRole('button', { name: 'Cancel', exact: true }).click();
  model.state = activeReviewFixture({ phase: 'AWAITING_FINAL_ASSIGNEE_DECISION', permissions: { ...reviewFixture().permissions, can_start_review: false } });
  model.state.cycle!.status = 'RETURNED_TO_ASSIGNEE'; await page.reload();
  await openAction(page, 'Rework');
  await expect(page.getByRole('dialog').getByRole('button', { name: 'Send for review', exact: true })).toHaveCount(0);
  await page.getByRole('dialog').getByRole('button', { name: 'Close', exact: true }).click();
  model.comments = [thread('historical', 'deleted', { selected_text: 'Historical code snippet' }), generalThread()];
  model.state = { ...model.state, phase: 'REWORK_REQUESTED', permissions: { ...model.state.permissions, can_comment: false },
    final_decision: { verdict: 'REWORK', actor_type: 'HUMAN', actor_id: 'owner', decided_at: '2026-10-08T10:04:00Z', payload: { instruction: 'Resolve boundary condition' } } };
  await page.reload();
  await expect(page.getByRole('button', { name: 'Actions', exact: true })).toHaveCount(0);
  await expect(page.locator('.monaco-editor')).toHaveCount(0);
  await expect(page.locator('.gate-comment-history > pre')).toHaveText('Historical code snippet');
  await expect(page.getByText('General discussion remains outside code review', { exact: true })).toHaveCount(0);
  await capture(page, 'closed-code-history'); expect(model.commands).toHaveLength(0); expect(errors).toEqual([]);
});

test('a losing reviewer reads the claimed slot without decision or comment actions', async ({ page }) => {
  const state = activeReviewFixture();
  state.slots[0] = { ...state.slots[0], status: 'IN_PROGRESS', reviewer_user_id: 'winner', reviewer_username: 'qa-winner' };
  state.permissions = { ...state.permissions, can_comment: false, can_review_decide: false, reviewer_role: null, reviewer_slot_id: null, reviewer_slot_version: null };
  const { model, errors } = await prepare(page, state, 'en', false, [thread('read-only')]);
  await loadedCode(page); await noAuxiliaryUi(page);
  await expect(page.getByRole('button', { name: 'Actions', exact: true })).toHaveCount(0);
  await expect(page.locator('[data-comment-id="read-only"]')).toBeVisible();
  await expect(page.getByRole('textbox', { name: 'Reply', exact: true })).toHaveCount(0);
  await page.getByRole('button', { name: 'Approval participants', exact: true }).click();
  await expect(page.getByText('qa-winner', { exact: true })).toBeVisible();
  expect(model.requests).toHaveLength(0); expect(model.decisions).toHaveLength(0); expect(errors).toEqual([]);
});

for (const [language, width] of [['ru', 390], ['en', 1440]] as const) {
  test(`localized decision drawer footer remains one row ${language} ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 1000 });
    const { errors } = await prepare(page, reviewFixture({
      role_candidates: [
        { user_id: 'po-user', role: 'PRODUCT_OWNER', username: 'po-login', display_name: 'Иван Петров' },
        { user_id: 'qa-user', role: 'QA', username: 'qa-login', display_name: 'Анна Смирнова' },
        { user_id: 'sa-user', role: 'SA', username: 'sa-login', display_name: 'Мария Иванова' },
      ], permissions: { ...reviewFixture().permissions, can_start_review: true },
    }), language, false, [thread('drawer-context')]);
    await loadedCode(page); await expect(page.locator('.hg-viewed-progress')).toContainText('1/2');
    const participants = page.getByRole('button', { name: language === 'ru' ? 'Участники согласования' : 'Approval participants', exact: true });
    await participants.click(); await expect(page.locator('.gate-review-people')).toBeVisible();
    await expect(page.getByRole('list', { name: language === 'ru' ? 'Участники согласования' : 'Approval participants' })).toBeVisible();
    await expect(page.locator('.gate-review-person')).toHaveCount(3);
    await expect(page.locator('.gate-review-person-copy > strong')).toHaveText(['Иван Петров', 'Анна Смирнова', 'Мария Иванова']);
    await expect(page.locator('.ant-popover:not(.ant-popover-hidden)')).toHaveCSS('opacity', '1');
    await expect.poll(() => page.locator('.gate-participants-popover:not(.ant-popover-hidden)').evaluate(element => {
      const rect = element.getBoundingClientRect();
      return rect.left >= 0 && rect.right <= innerWidth;
    })).toBe(true);
    await capture(page, `${language}-participants-${width}`); await participants.click();
    await page.getByRole('button', { name: /^(Actions|Действия)$/ }).click();
    await expect(page.locator('.gate-review-actions-menu:visible .gate-review-action-copy small')).toHaveCount(3);
    await expect(page.locator('.gate-review-actions-menu:visible')).toHaveCSS('opacity', '1');
    expect(await page.locator('.gate-review-actions-menu:visible .gate-review-outline-icon').evaluateAll(icons =>
      icons.every(icon => { const rect = icon.getBoundingClientRect(); return rect.width === 17 && rect.height === 17; }))).toBe(true);
    await capture(page, `${language}-actions-${width}`);
    await page.getByRole('button', { name: /^(Actions|Действия)$/ }).click();
    await noAuxiliaryUi(page);
    const copy = language === 'ru' ? { approve: 'Одобрить', rework: 'Доработка', send: 'Отправить на ревью', confirm: ['Одобрить', 'Отправить на доработку'] }
      : { approve: 'Approve', rework: 'Rework', send: 'Send for review', confirm: ['Approve', 'Send for rework'] };
    for (const [index, action] of [copy.approve, copy.rework].entries()) {
      await openAction(page, action);
      const drawer = page.getByRole('dialog');
      const buttons = drawer.locator('.human-gate-decision-footer > button');
      await expect(buttons).toHaveCount(2);
      await expect(drawer.getByRole('button', { name: copy.send, exact: true })).toBeVisible();
      await expect(drawer.getByRole('button', { name: copy.confirm[index], exact: true })).toBeVisible();
      if (index === 1) {
        await expect(drawer.getByRole('textbox')).toHaveCount(1);
        await expect(drawer.getByRole('checkbox', { name: language === 'ru' ? 'Сохранить изменения' : 'Keep changes', exact: true })).toBeVisible();
      }
      await expect.poll(() => buttons.evaluateAll(elements => {
        const bounds = elements.map(element => element.getBoundingClientRect());
        return Math.abs(bounds[0].top - bounds[1].top) < 2 && bounds.every(rect => rect.left >= 0 && rect.right <= innerWidth + 1);
      })).toBe(true);
      await capture(page, `${language}-${index ? 'rework' : 'approve'}-${width}`);
      await drawer.locator('.ant-drawer-close').click();
    }
    expect(errors).toEqual([]);
  });
}

// No replacement general composer is introduced: API general roots and revision mismatches never attach to code.
for (const [width, compact] of [[1440, true], [390, false]] as const) {
  test(`inline threads retain reply drafts and responsive code layout ${width}px ${compact ? 'compact' : 'standalone'}`, async ({ page }) => {
    await page.setViewportSize({ width, height: 1000 });
    const { model, errors } = await prepare(page, activeReviewFixture(), 'en', compact,
      [thread('visible'), thread('mismatch', 'review', { head_sha: 'c'.repeat(40) }), generalThread()]);
    await loadedCode(page); await noAuxiliaryUi(page);
    const root = page.locator('[data-comment-id="visible"]');
    await expect(root).toBeVisible(); await expect(page.locator('[data-comment-id="mismatch"], [data-comment-id="general"]')).toHaveCount(0);
    const replyDraft = root.getByRole('textbox', { name: 'Reply', exact: true });
    await replyDraft.click({ position: { x: 5, y: 10 } }); await replyDraft.pressSequentially('Draft survives file and layout changes');
    await expect(replyDraft).toHaveValue('Draft survives file and layout changes');
    const editorBounds = await root.evaluate(element => element.closest('.monaco-editor')!.getBoundingClientRect().toJSON());
    await page.mouse.move(editorBounds.right - 70, editorBounds.top + editorBounds.height / 2);
    await page.mouse.wheel(0, -2000);
    // Monaco owns its scrolling; DOM scrollIntoView cannot reveal a header above the editor's clipping area.
    await page.evaluate(() => (window as any).monaco.editor.getEditors()
      .filter((editor: any) => editor.getDomNode()?.isConnected).forEach((editor: any) => editor.setScrollTop(0)));
    await root.locator('.gate-inline-thread-toggle').click();
    await expect(root.getByRole('textbox', { name: 'Reply', exact: true })).toBeHidden();
    await root.locator('.gate-inline-thread-toggle').click();
    await expect(root.getByRole('textbox', { name: 'Reply', exact: true })).toHaveValue('Draft survives file and layout changes');
    const reads = model.reads.length;
    await expect.poll(() => model.reads.length, { timeout: 15000 }).toBeGreaterThan(reads);
    await selectFile(page, 'main/src/other.ts'); await loadedCode(page, 'const other = 2;\n');
    await expect(root).toHaveCount(0);
    await selectFile(page, 'main/src/review.ts'); await loadedCode(page);
    await expect(root.getByRole('textbox', { name: 'Reply', exact: true })).toHaveValue('Draft survives file and layout changes');
    const files = page.getByRole('region', { name: 'Files', exact: true });
    await expect(files).toBeVisible();
    expect(await files.evaluate(element => { const rect = element.getBoundingClientRect(); return rect.left >= 0 && rect.right <= innerWidth + 1; })).toBe(true);
    await expect(page.locator('.monaco-editor:visible').first()).toBeVisible();
    if (compact) {
      await page.getByRole('button', { name: 'Fullscreen Graph panel', exact: true }).click();
      await expect.poll(() => page.evaluate(() => !!document.fullscreenElement)).toBe(true);
      await expect(root.getByRole('textbox', { name: 'Reply', exact: true })).toHaveValue('Draft survives file and layout changes');
    }
    await capture(page, `inline-${width}-${compact ? 'compact-fullscreen' : 'standalone'}`);
    expect(errors).toEqual([]);
  });
}

test('inline discussions fit the visible pane with long code lines, horizontal scrolling and resizing', async ({ page }) => {
  const code = { original: 'const total = 1;\n' + 'x'.repeat(1000) + '\n', modified: 'const total = 2;\n' + 'x'.repeat(1000) + '\n' };
  const { errors } = await prepare(page, activeReviewFixture(), 'en', false, [
    thread('base-width', 'review', { diff_side: 'BASE', selected_text: 'const total = 1;' }), thread('head-width'),
  ], code);
  await loadedCode(page, code.modified);
  const head = page.locator('[data-comment-id="head-width"]');
  await expect(head).toBeVisible();
  await expect.poll(() => page.evaluate(content => {
    const editor = (window as any).monaco.editor.getEditors().find((candidate: any) =>
      candidate.getDomNode()?.isConnected && candidate.getModel()?.getValue() === content);
    return editor.getScrollWidth() - editor.getLayoutInfo().contentWidth;
  }, code.modified)).toBeGreaterThan(1000);
  const fitVisiblePanes = async () => expect.poll(() => page.evaluate(() => {
    const threads = [...document.querySelectorAll('.code-inline-thread-content [data-comment-id]')]
      .filter(element => element.getBoundingClientRect().width > 0);
    return threads.length > 0 && threads.every(element => {
      const pane = element.closest('.monaco-editor')!.getBoundingClientRect();
      return [element, ...element.querySelectorAll('textarea, .gate-inline-reply-actions button')].every(node => {
        const rect = node.getBoundingClientRect();
        return rect.width > 0 && rect.left >= pane.left && rect.right <= pane.right;
      });
    });
  })).toBe(true);
  await fitVisiblePanes();
  await page.evaluate(content => {
    const editor = (window as any).monaco.editor.getEditors().find((candidate: any) =>
      candidate.getDomNode()?.isConnected && candidate.getModel()?.getValue() === content);
    editor.setScrollLeft(600);
  }, code.modified);
  await expect.poll(() => page.evaluate(content => (window as any).monaco.editor.getEditors().find((candidate: any) =>
    candidate.getDomNode()?.isConnected && candidate.getModel()?.getValue() === content).getScrollLeft(), code.modified)).toBeGreaterThan(0);
  // Monaco paints its translated view zones on the next animation frame.
  await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
  await fitVisiblePanes();
  await head.getByRole('textbox', { name: 'Reply', exact: true }).fill('Reply remains usable beside long code');
  await capture(page, 'long-line-thread-width');
  await page.setViewportSize({ width: 1100, height: 1000 });
  await fitVisiblePanes();
  await page.getByText('Inline', { exact: true }).click(); await fitVisiblePanes();
  await page.getByText('Source', { exact: true }).click(); await fitVisiblePanes();
  await expect(head.getByRole('textbox', { name: 'Reply', exact: true })).toHaveValue('Reply remains usable beside long code');
  expect(errors).toEqual([]);
});

test('collapsed thread is centered between code rows even beside an expanded original-side thread', async ({ page }) => {
  const { errors } = await prepare(page, activeReviewFixture(), 'en', false, [
    thread('base-centered', 'review', { diff_side: 'BASE', selected_text: 'const total = 1;' }),
    thread('head-centered'),
  ]);
  await loadedCode(page);
  const head = page.locator('[data-comment-id="head-centered"]');
  await head.locator('.gate-inline-thread-toggle').click();
  await expect.poll(() => head.evaluate(element => {
    const editor = element.closest('.monaco-editor')!;
    const lines = editor.querySelectorAll('.view-lines .view-line');
    const block = element.getBoundingClientRect();
    return Math.abs(block.top - lines[0].getBoundingClientRect().bottom - (lines[1].getBoundingClientRect().top - block.bottom));
  })).toBeLessThanOrEqual(1);
  await capture(page, 'collapsed-thread-centered');
  await head.locator('.gate-inline-thread-toggle').click();
  await expect(head.getByRole('textbox', { name: 'Reply', exact: true })).toBeVisible();
  expect(errors).toEqual([]);
});

test('collapsed thread stays centered after scrolling past Monaco large-coordinate rebasing', async ({ page }) => {
  const line = 27000;
  const { model, errors } = await prepare(page, activeReviewFixture(), 'en', false, [
    thread('long-file', 'review', { range: { start_line: line, start_column: 1, end_line: line, end_column: 17 } }),
  ]);
  const prefix = 'const value = 0;\n'.repeat(line - 1);
  model.code = { original: prefix + 'const total = 1;\nconst next = 0;\n', modified: prefix + 'const total = 2;\nconst next = 0;\n' };
  await page.reload(); await loadedCode(page, model.code.modified);
  await page.evaluate(({ content, lineNumber }) => {
    const editor = (window as any).monaco.editor.getEditors().find((candidate: any) =>
      candidate.getDomNode()?.isConnected && candidate.getModel()?.getValue() === content);
    editor.revealLineInCenter(lineNumber);
  }, { content: model.code.modified, lineNumber: line });
  const root = page.locator('[data-comment-id="long-file"]');
  await root.locator('.gate-inline-thread-toggle').click();
  // Let Monaco render its rebased zone coordinates and the thread layout settle.
  await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(() => requestAnimationFrame(resolve)))));
  await expect.poll(() => root.evaluate(element => {
    const editor = element.closest('.monaco-editor')!;
    const lines = [...editor.querySelectorAll('.view-lines .view-line')];
    const anchor = lines.find(row => row.textContent?.replaceAll('\u00a0', ' ') === 'const total = 2;');
    const next = lines.find(row => row.textContent?.replaceAll('\u00a0', ' ') === 'const next = 0;');
    if (!anchor || !next) return Infinity;
    const block = element.getBoundingClientRect();
    return Math.abs(block.top - anchor.getBoundingClientRect().bottom - (next.getBoundingClientRect().top - block.bottom));
  })).toBeLessThanOrEqual(1);
  await root.locator('.gate-inline-thread-toggle').click();
  await expect(root.getByRole('textbox', { name: 'Reply', exact: true })).toBeVisible();
  expect(errors).toEqual([]);
});

test('commented-file filter isolates repositories and preserves Diff, Source, inline modes and viewed denominator', async ({ page }) => {
  const { model, errors } = await prepare(page, activeReviewFixture(), 'en', false,
    [thread('base', 'review', { diff_side: 'BASE', selected_text: 'const total = 1;' }), thread('head'), generalThread()]);
  model.changes.push({ path: 'src/review.ts', repo_alias: 'alt', workspace_path: 'alt/src/review.ts', status: 'modified', added: 1, removed: 1, is_binary: false });
  await page.reload(); await loadedCode(page);
  const base = page.locator('[data-comment-id="base"]'), head = page.locator('[data-comment-id="head"]');
  await expect(base).toBeVisible(); await expect(head).toBeVisible();
  const filter = page.getByRole('checkbox', { name: 'Only files with comments', exact: true });
  await filter.check();
  const files = page.getByRole('region', { name: 'Files', exact: true });
  await expect(files.locator('button[title="main/src/review.ts"]')).toBeVisible();
  await expect(files.locator('button[title="main/src/other.ts"],button[title="alt/src/review.ts"]')).toHaveCount(0);
  await expect(page.locator('.hg-viewed-progress')).toContainText('/3');
  await page.getByText('Inline', { exact: true }).click(); await expect(base).toBeVisible(); await expect(head).toBeVisible();
  await page.getByText('Source', { exact: true }).click(); await loadedCode(page);
  await expect(base).toHaveCount(0); await expect(head).toBeVisible();
  await head.getByRole('textbox', { name: 'Reply', exact: true }).fill('Retain draft across display modes');
  await page.getByText('Diff', { exact: true }).click();
  await expect(base).toBeVisible(); await expect(head.getByRole('textbox', { name: 'Reply', exact: true })).toHaveValue('Retain draft across display modes');
  await page.getByText('Side by side', { exact: true }).click();
  expect(await base.evaluate(element => !!element.closest('.editor.original'))).toBe(true);
  expect(await head.evaluate(element => !!element.closest('.editor.modified'))).toBe(true);
  await filter.uncheck(); await selectFile(page, 'alt/src/review.ts'); await loadedCode(page);
  await expect(base).toHaveCount(0); await expect(head).toHaveCount(0);
  await selectFile(page, 'main/src/review.ts'); await expect(head).toBeVisible();
  await capture(page, 'filter-repositories-and-diff'); expect(errors).toEqual([]);
});

test('real Monaco selection recovers 409 only after both explicit refresh reads succeed', async ({ page }) => {
  const { model, errors } = await prepare(page, activeReviewFixture());
  const dialog = await openCodeComment(page);
  await expect(dialog).not.toContainText(baseSha); await expect(dialog).not.toContainText(headSha);
  await dialog.getByRole('textbox', { name: 'Review comment', exact: true }).fill('Retain selected code and draft after conflict');
  model.failPost = true; await dialog.getByRole('button', { name: 'Save comment', exact: true }).click();
  await expect(dialog.getByText('CONFLICT: Discussion state changed')).toBeVisible();
  await expect(dialog.getByRole('button', { name: 'Save comment', exact: true })).toBeDisabled();
  const original = model.requests[0];
  expect(original).toMatchObject({ repository_alias: 'main', file_path: 'src/review.ts', diff_side: 'HEAD',
    base_sha: baseSha, head_sha: headSha, selected_text: 'const total = 2;', client_request_id: expect.any(String) });
  const refresh = dialog.getByRole('button', { name: /Refresh review$/ });
  for (const failingRead of ['review', 'comments'] as const) {
    model.failRead = failingRead;
    await Promise.all([
      page.waitForResponse(response => response.status() === 503 && response.url().endsWith(failingRead === 'review' ? '/review' : '/review-comments')),
      refresh.click(),
    ]);
    await expect(dialog.getByText('Unable to load or update review', { exact: true })).toBeVisible();
    await expect(refresh).not.toHaveClass(/ant-btn-loading/, { timeout: 15000 });
    await expect(dialog.getByRole('textbox', { name: 'Review comment', exact: true })).toHaveValue('Retain selected code and draft after conflict');
    await expect(dialog.getByRole('button', { name: 'Save comment', exact: true })).toBeDisabled();
    expect(model.requests).toHaveLength(1);
  }
  model.failRead = ''; model.failPost = false;
  await Promise.all([
    page.waitForResponse(response => response.status() === 200 && response.url().endsWith('/review-comments')),
    refresh.click(),
  ]);
  await expect(dialog.getByRole('button', { name: 'Save comment', exact: true })).toBeEnabled();
  expect(model.requests).toHaveLength(1);
  await dialog.getByRole('button', { name: 'Save comment', exact: true }).click(); await expect(dialog).toHaveCount(0);
  await expect(page.locator(`[data-comment-id="${commentId}"]`)).toContainText('Retain selected code and draft after conflict');
  expect(model.requests).toHaveLength(2); expect(model.requests[1].client_request_id).not.toBe(original.client_request_id);
  expect(model.requests[1].expected_slot_version).toBeUndefined(); expect(model.state.slots[0].reviewer_user_id).toBeNull();
  await page.reload(); await expect(page.locator(`[data-comment-id="${commentId}"]`)).toBeVisible();
  await capture(page, 'selection-409-recovered'); expect(errors).toEqual([]);
});

test('inline reply retries retain the original request and decisions remain deliberate and immutable', async ({ page }) => {
  const { model, errors } = await prepare(page, activeReviewFixture(), 'en', false, [thread('reply-root')]);
  const root = page.locator('[data-comment-id="reply-root"]'); await expect(root).toBeVisible();
  await root.getByRole('textbox', { name: 'Reply', exact: true }).fill('Retry this reply once');
  model.failReply = true; await root.getByRole('button', { name: 'Send reply', exact: true }).click();
  await expect(root.getByText(/Reply temporarily unavailable/)).toBeVisible();
  model.failReply = false; await root.getByRole('button', { name: 'Retry original request', exact: true }).click();
  await expect(root.getByText('Retry this reply once', { exact: true })).toBeVisible();
  expect(model.replies).toHaveLength(2); expect(model.replies[1]).toEqual(model.replies[0]);
  expect(model.replies[0].key).toBe(model.replies[0].client_request_id); expect(model.state.slots[0].reviewer_user_id).toBeNull();
  await openAction(page, 'Approve');
  const dialog = page.getByRole('dialog');
  await dialog.getByRole('textbox', { name: 'Decision comment', exact: true }).fill('Checked implementation');
  await dialog.getByRole('button', { name: 'Cancel', exact: true }).click(); expect(model.decisions).toHaveLength(0);
  await openAction(page, 'Approve');
  await expect(dialog.getByRole('textbox', { name: 'Decision comment', exact: true })).toHaveValue('Checked implementation');
  await dialog.getByRole('button', { name: 'Confirm decision', exact: true }).click();
  await expect.poll(() => model.decisions.length).toBe(1);
  expect(model.decisions[0]).toMatchObject({ comment: 'Checked implementation', reviewer_role: 'QA', verdict: 'APPROVE' });
  await expect(page.getByRole('button', { name: 'Actions', exact: true })).toHaveCount(0);
  await root.getByRole('textbox', { name: 'Reply', exact: true }).fill('Discussion continues after verdict');
  await root.getByRole('button', { name: 'Send reply', exact: true }).click();
  await expect(root.getByText('Discussion continues after verdict', { exact: true })).toBeVisible();
  expect(model.decisions).toHaveLength(1); expect(errors).toEqual([]);
});

for (const closed of [true]) {
  test(`uncertain code-comment replay retains a newer draft ${closed ? 'after closure' : 'while open'}`, async ({ page }) => {
    const { model, errors } = await prepare(page, activeReviewFixture());
    const dialog = await openCodeComment(page);
    const body = dialog.getByRole('textbox', { name: 'Review comment', exact: true });
    await body.fill('Accepted response was lost'); model.loseRootResponseOnce = true;
    await dialog.getByRole('button', { name: 'Save comment', exact: true }).click();
    const retry = dialog.getByRole('button', { name: 'Retry original request', exact: true });
    await expect(retry).toBeVisible();
    await expect(dialog.getByRole('button', { name: /Save comment$/ })).not.toHaveClass(/ant-btn-loading/, { timeout: 15000 });
    await body.fill('Separate newer draft');
    if (closed) {
      model.state = { ...model.state, phase: 'APPROVED', permissions: { ...model.state.permissions, can_comment: false } };
      await expect(page.getByText('Show diff', { exact: true })).toBeVisible({ timeout: 15000 });
      await expect(dialog.getByRole('button', { name: /Save comment$/ })).toBeDisabled();
    }
    await retry.click(); await expect(retry).toHaveCount(0);
    await expect(body).toHaveValue('Separate newer draft');
    expect(model.requests).toHaveLength(2); expect(model.requests[1]).toEqual(model.requests[0]);
    expect(model.rootKeys[1]).toBe(model.rootKeys[0]); expect(model.comments).toHaveLength(1);
    if (closed) {
      await expect(dialog.getByRole('button', { name: /Save comment$/ })).toBeDisabled();
      await dialog.getByRole('button', { name: 'Cancel', exact: true }).click();
      await expect(page.locator(`[data-comment-id="${commentId}"]`)).toContainText('Accepted response was lost');
      await expect(page.getByRole('textbox', { name: 'Reply', exact: true })).toHaveCount(0);
    } else {
      await dialog.getByRole('button', { name: 'Save comment', exact: true }).click(); await expect(dialog).toHaveCount(0);
      expect(model.requests).toHaveLength(3); expect(model.requests[2].client_request_id).not.toBe(model.requests[0].client_request_id);
      await expect(page.getByText('Separate newer draft', { exact: true })).toBeVisible();
    }
    expect(model.state.slots[0].reviewer_user_id).toBeNull(); expect(errors).toEqual([]);
  });
}

for (const [language, width] of [['ru', 390], ['en', 1440]] as const) {
  test(`assignee sees the saved reviewer rework reason ${language} ${width}px`, async ({ page }) => {
    await page.setViewportSize({ width, height: 1000 });
    const state = activeReviewFixture();
    const excludedReason = 'Этот комментарий не включать в инструкцию.';
    state.slots.push({ ...state.slots[0]!, id: 'slot-sa', reviewer_role: 'SA', reviewer_user_id: 'analyst',
      reviewer_username: 'analyst', status: 'REWORK_REQUESTED', decision_comment: excludedReason });
    const { model, errors } = await prepare(page, state, language, false, [thread('code-note')]);
    const reason = 'Проверьте обработку пустого значения.\nДобавьте проверку перед сохранением.';
    await openAction(page, language === 'ru' ? 'Доработка' : 'Rework');
    const decision = page.getByRole('dialog');
    await decision.getByRole('textbox', { name: language === 'ru' ? 'Комментарий к решению' : 'Decision comment', exact: true }).fill(reason);
    await decision.getByRole('button', { name: language === 'ru' ? 'Подтвердить решение' : 'Confirm decision', exact: true }).click();
    await expect.poll(() => model.decisions.length).toBe(1);
    expect(model.decisions[0]).toMatchObject({ verdict: 'REWORK', comment: reason });
    model.state = { ...model.state, phase: 'AWAITING_FINAL_ASSIGNEE_DECISION', permissions: { ...reviewFixture().permissions } };
    model.state.cycle!.status = 'RETURNED_TO_ASSIGNEE';
    model.displayNames.set('viewer', 'Иван Петров');
    model.displayNames.set('analyst', 'Анна Смирнова');
    await page.reload();
    await openAction(page, language === 'ru' ? 'Доработка' : 'Rework');
    const drawer = page.getByRole('dialog');
    const reasons = drawer.getByRole('region', { name: language === 'ru' ? 'Причины доработки' : 'Reasons for rework', exact: true });
    await expect(reasons.getByText('Иван Петров', { exact: true })).toBeVisible();
    await expect(reasons.getByText('QA', { exact: true })).toBeVisible();
    await expect(reasons.locator('.gate-reviewer-rework-comment-body').first()).toHaveText(reason);
    const firstChoice = reasons.getByRole('checkbox', { name: /Проверьте обработку пустого значения/ });
    const secondChoice = reasons.getByRole('checkbox', { name: /Этот комментарий не включать/ });
    await expect(firstChoice).toBeChecked(); await expect(secondChoice).toBeChecked();
    await secondChoice.uncheck();
    const picker = drawer.getByRole('region', { name: language === 'ru' ? 'Комментарии ревью' : 'Comments for rework', exact: true });
    await picker.getByRole('checkbox', { name: language === 'ru' ? 'Выбрать все' : 'Select all', exact: true }).uncheck();
    await drawer.locator('.ant-drawer-close').click(); await openAction(page, language === 'ru' ? 'Доработка' : 'Rework');
    const reads = model.reads.length;
    await expect.poll(() => model.reads.length, { timeout: 15000 }).toBeGreaterThan(reads);
    await expect(secondChoice).not.toBeChecked();
    const confirm = drawer.getByTestId('gate-rework-confirm');
    await firstChoice.uncheck(); await expect(confirm).toBeDisabled();
    await firstChoice.check(); await expect(confirm).toBeEnabled();
    await drawer.locator('.gate-rework-instruction-preview > summary').click();
    const instruction = await drawer.locator('.gate-rework-instruction-preview > pre').innerText();
    expect(instruction).toBe(`• Иван Петров (QA): ${reason}`);
    await capture(page, `reviewer-rework-reasons-${language}`);
    await confirm.click();
    await expect.poll(() => model.commands.length).toBe(1);
    expect(model.commands[0].body).toMatchObject({ instruction, review_comments_included: true });
    expect(errors).toEqual([]);
  });
}

for (const method of ['direct', 'start-review'] as const) {
  test(`rework ${method} submits exactly the selected code instruction and marker`, async ({ page }) => {
    const root = thread('selected', 'review', { body: 'Root context', replies: [
      { ...thread('selected').replies![0], id: 'keep', body: 'Keep selected reply' },
      { ...thread('selected').replies![0], id: 'omit', body: 'Omit unchecked reply' }] });
    const { model, errors } = await prepare(page, reviewFixture({ permissions: { ...reviewFixture().permissions, can_start_review: true } }),
      'en', false, [root, thread('singleton', 'other', { body: 'Omit unchecked singleton', replies: [] }), generalThread()]);
    await openAction(page, 'Rework');
    const drawer = page.getByRole('dialog');
    const picker = drawer.getByRole('region', { name: 'Comments for rework', exact: true });
    await expect(picker.getByText('General discussion remains outside code review', { exact: true })).toHaveCount(0);
    await picker.getByRole('button', { name: 'Show replies (2)', exact: true }).click();
    await picker.getByRole('checkbox', { name: 'Include in instruction: Omit unchecked reply', exact: true }).uncheck();
    await picker.getByRole('checkbox', { name: 'Include in instruction: Omit unchecked singleton', exact: true }).uncheck();
    await expect(picker.getByRole('checkbox', { name: 'Include in instruction: Root context', exact: true })).toBeChecked({ indeterminate: true });
    await drawer.getByTestId('gate-rework-instruction').fill('Manual rework instruction');
    await drawer.locator('.ant-drawer-close').click(); await openAction(page, 'Rework');
    await expect(picker.getByRole('checkbox', { name: 'Include in instruction: Root context', exact: true })).toBeChecked({ indeterminate: true });
    const reads = model.reads.length; await expect.poll(() => model.reads.length, { timeout: 15000 }).toBeGreaterThan(reads);
    await drawer.locator('.gate-rework-instruction-preview > summary').click();
    const instruction = await drawer.locator('.gate-rework-instruction-preview > pre').innerText();
    expect(instruction).toContain('Manual rework instruction'); expect(instruction).toContain('main/src/review.ts');
    expect(instruction).toContain('HEAD'); expect(instruction).toContain('L1:1'); expect(instruction).toContain('Root context');
    expect(instruction).toContain('Keep selected reply'); expect(instruction).not.toContain('Omit unchecked'); expect(instruction).not.toContain('General discussion');
    await capture(page, `rework-${method}-preview`);
    await drawer.getByRole('button', { name: method === 'direct' ? 'Send for rework' : 'Send for review', exact: true }).click();
    await expect.poll(() => model.commands.length).toBe(1);
    const sent = method === 'direct' ? model.commands[0].body : model.commands[0].body.rework;
    expect(sent.instruction).toBe(instruction); expect(sent.review_comments_included).toBe(true);
    expect(model.commands[0].endpoint).toMatch(method === 'direct' ? /\/request-rework$/ : /\/start-review$/);
    expect(errors).toEqual([]);
  });
}
