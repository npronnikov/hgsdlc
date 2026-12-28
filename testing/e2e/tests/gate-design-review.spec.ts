import { createHash, randomUUID } from 'node:crypto';
import { expect, test, type APIResponse } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { GateConsole } from '../pages/GateConsole';
import { chooseAntSelectOption } from '../lib/antd';

interface Profile { id: string; resource_version: number }
interface GitSource {
  repository_alias: string;
  file_path: string;
  base_sha: string;
  head_sha: string;
  modified_content: string;
}
interface VisualComment {
  id: string;
  context_type: 'VISUAL';
  visual_context: { file_sha256: string; element_id?: string; element_path?: string; quote: string;
    viewport: { width: number; height: number }; point: { x: number; y: number } };
  artifact_context?: { workspace_path: string; content_sha256: string };
  author_username: string;
  body: string;
  replies: { id: string; body: string }[];
}

async function data<T>(response: Pick<APIResponse, 'ok' | 'status' | 'text' | 'json'>): Promise<T> {
  expect(response.ok(), `HTTP ${response.status()}: ${await response.text()}`).toBe(true);
  return (await response.json() as { data: T }).data;
}

async function prepare(world: World, flow: string) {
  const suffix = randomUUID().slice(0, 8);
  const owner = `design_owner_${suffix}`;
  const developer = `design_dev_${suffix}`;
  const outsider = `design_outside_${suffix}`;
  const password = `e2e-${randomUUID()}`;
  await world.withNewTeam(`Design review ${suffix}`);
  const teamId = world.teamId;
  await world.withUser({ username: owner, password, teamRole: 'PRODUCT_OWNER', teamId });
  await world.withUser({ username: developer, password, teamRole: 'DEV', teamId });
  const projectName = `Design project ${suffix}`;
  await world.withProject({ name: projectName, teamId });
  await world.publishFlow(flow);
  const poToken = await world.userToken(owner);
  const devToken = await world.userToken(developer);
  const profileName = `Design feature ${suffix}`;
  const created = await data<Profile>(await world.request.put(`/api/projects/${world.projectId}/launch-profiles`, {
    headers: world.authHeaders(devToken), data: { name: profileName,
      flow_canonical_name: world.flowCanonicalName, flow_repository_alias: 'main', publish_mode: 'local',
      gate_mode: 'require_po_gates_only', external_gate_bindings: {}, expected_resource_version: null },
  }));
  const profile = await data<Profile>(await world.request.put(
    `/api/projects/${world.projectId}/launch-profiles/${created.id}/product-owner-access`, {
      headers: world.authHeaders(devToken), data: { shared_with_product_owner: true, product_owner_repository_alias: 'main',
        expected_resource_version: created.resource_version },
    },
  ));
  await world.withNewTeam(`Outside design ${suffix}`);
  await world.withUser({ username: outsider, password, teamRole: 'PRODUCT_OWNER', teamId: world.teamId });
  return { owner, poToken, outsiderToken: await world.userToken(outsider), projectName, profileName, profile };
}

test('Product Owner opens ordinary project HTML, saves and reloads a point, replies and selects Rework feedback', async ({ browser, request }) => {
  test.setTimeout(120_000);
  const world = new World(request);
  const { owner, poToken, outsiderToken, projectName, profileName } = await prepare(world, 'project-html-review');
  const context = await browser.newContext({ storageState: await world.userStorageStatePath(owner) });
  try {
    const page = await context.newPage();
    await page.goto('/#/run-launch');
    await chooseAntSelectOption(page, page.getByTestId('launch-project'), projectName);
    await chooseAntSelectOption(page, page.locator('.run-launch-profile-search'), profileName);
    await page.locator('#run-launch-feature-request').fill('Review project mockups');
    const launched = page.waitForResponse(response => response.url().includes('/launch-profiles/')
      && response.url().endsWith('/runs') && response.request().method() === 'POST');
    await page.getByTestId('launch-run').click();
    world.runId = (await data<{ run_id: string }>(await launched)).run_id;
    const gateId = await world.waitForGate('human_approval', 60_000);
    const review = page.getByTestId('simple-toggle-gate');
    await expect(review).toHaveAccessibleName(/Open review materials|Открыть материалы на ревью/i);
    await review.click();
    await expect(page.getByTestId('simple-fullscreen')).toBeVisible();
    await expect(page).toHaveURL(new RegExp(`run-console.*runId=${world.runId}`));
    const console = new GateConsole(page);
    const first = 'main/docs/product/feature/review/screens/index.html';
    const detail = 'main/docs/product/feature/review/screens/detail.htm';
    const stylesheet = 'main/docs/product/feature/review/design-system/tokens.css';
    const svg = 'main/docs/product/feature/review/assets/logo.svg';
    const open = (path: string) => page.getByTitle(path, { exact: true }).and(page.getByRole('button')).click();
    const url = `/api/runtime/gates/${gateId}/review-comments`;
    const comments = async () => data<VisualComment[]>(await request.get(url, { headers: world.authHeaders(poToken) }));
    const source = async (path: string) => data<GitSource>(await request.get(`/api/gates/${gateId}/diff`, {
      headers: world.authHeaders(poToken), params: { path },
    }));
    const sourceSelection = (file: GitSource, elementId: string, quote: string) => ({
      repository_alias: file.repository_alias, file_path: file.file_path, base_sha: file.base_sha, head_sha: file.head_sha,
      diff_side: 'HEAD', visual_context: { file_sha256: createHash('sha256').update(file.modified_content).digest('hex'),
        element_id: elementId, point: { x: 0.4, y: 0.6 }, viewport: { width: 1440, height: 900 }, quote },
    });
    const editorLanguage = () => page.evaluate(() => {
      const monaco = (window as Window & { monaco?: { editor: { getEditors(): Array<{
        getDomNode(): HTMLElement | null; getModel(): { getLanguageId(): string } | null;
      }> } } }).monaco;
      return monaco?.editor.getEditors().find(editor => editor.getDomNode()?.getBoundingClientRect().width)?.getModel()?.getLanguageId();
    });
    await open(stylesheet);
    await expect.poll(editorLanguage).toBe('css');
    await open(svg);
    await expect(page.getByRole('img', { name: svg, exact: true })).toBeVisible();
    await expect(page.getByRole('img', { name: svg, exact: true })).toHaveCSS('object-fit', 'contain');
    await page.getByTestId('design-review-viewport').click();
    await page.getByRole('menuitem', { name: 'Mobile' }).click();
    await expect(page.getByTestId('design-review-image')).toHaveCSS('width', '390px');
    await page.getByTestId('design-review-zoom').click();
    await page.getByRole('slider').press('End');
    await expect(page.getByTestId('design-review-image')).toHaveCSS('transform', 'matrix(2, 0, 0, 2, 0, 0)');
    await page.getByRole('button', { name: 'Fit width' }).click();
    await page.getByTestId('design-review-zoom').click();
    await page.getByTestId('design-review-mode').click();
    const addImageComment = page.getByTestId('design-review-image').getByRole('button', { name: 'Add comment' });
    await expect(addImageComment).toBeVisible();
    await page.mouse.move(0, 0);
    await page.getByTestId('design-review-mode').blur();
    await expect.poll(async () => {
      const modeColor = await page.getByTestId('design-review-mode').evaluate(node => getComputedStyle(node).backgroundColor);
      const plusColor = await addImageComment.evaluate(node => getComputedStyle(node).backgroundColor);
      return modeColor === plusColor;
    }).toBe(true);
    const imageColor = await addImageComment.evaluate(node => getComputedStyle(node).backgroundColor);
    await addImageComment.click();
    await expect(page.getByRole('dialog').getByText('Entire image')).toBeVisible();
    await page.getByTestId('gate-comment-body').fill('Review the entire logo');
    const imageSaved = page.waitForResponse(response => new URL(response.url()).pathname === url && response.request().method() === 'POST');
    await page.getByTestId('gate-comment-save').click();
    const imageComment = await data<VisualComment>(await imageSaved);
    expect(imageComment.visual_context).toMatchObject({ point: { x: 0.5, y: 0.5 }, quote: '', viewport: { width: 390, height: 844 } });
    expect(imageComment.visual_context.element_id).toBeUndefined();
    expect(imageComment.visual_context.element_path).toBeUndefined();
    await expect(page.getByTestId('gate-comment-body')).toBeHidden();
    await page.getByTestId('design-review-mode').click();
    await expect(page.locator(`[data-hgsdlc-marker="${imageComment.id}"]`)).toBeVisible();
    await page.getByRole('radio', { name: 'Source', exact: true }).locator('..').click();
    await expect.poll(editorLanguage).toBe('xml');
    await open(first);
    const frame = page.frameLocator('[data-testid="design-review-frame"]');
    await expect(frame.getByRole('heading', { name: 'Project mockup' })).toHaveCSS('color', 'rgb(17, 34, 51)');
    await expect(page.getByTestId('design-review-workbench')).not.toContainText(first);
    await expect.poll(() => page.getByTestId('design-review-canvas').evaluate(node => {
      const canvas = node.getBoundingClientRect();
      const preview = node.querySelector('iframe')!.getBoundingClientRect();
      return preview.left - canvas.left >= 15 && canvas.right - preview.right >= 15;
    })).toBe(true);
    await expect(frame.getByAltText('Logo')).toHaveAttribute('src', /^data:image\/svg\+xml;base64,/);
    await page.getByRole('radio', { name: 'Source', exact: true }).locator('..').click();
    await expect(page.getByTestId('design-review-frame')).toHaveCount(0);
    await expect(page.locator('.monaco-editor:visible')).toBeVisible();
    await page.getByRole('radio', { name: 'Diff', exact: true }).locator('..').click();
    await expect(page.getByTestId('design-review-frame')).toHaveCount(0);
    await page.getByRole('radio', { name: 'Preview', exact: true }).locator('..').click();
    await expect(frame.getByRole('heading', { name: 'Project mockup' })).toBeVisible();
    await frame.getByRole('link', { name: 'Details' }).click();
    await expect(frame.getByRole('heading', { name: 'Detail mockup' })).toBeVisible();
    await page.getByTestId('design-review-viewport').click();
    await page.getByRole('menuitem', { name: 'Mobile' }).click();
    await expect(page.getByTestId('design-review-frame')).toHaveCSS('width', '390px');
    await page.getByTestId('design-review-zoom').click();
    await page.getByRole('slider').press('End');
    await expect(page.getByTestId('design-review-frame')).toHaveCSS('transform', 'matrix(2, 0, 0, 2, 0, 0)');
    await expect.poll(() => page.getByTestId('design-review-canvas').evaluate(node => {
      const area = node.getBoundingClientRect();
      const frame = node.querySelector('iframe')!.getBoundingClientRect();
      return Math.max(Math.abs(frame.left + frame.width / 2 - area.left - node.clientWidth / 2),
        Math.abs(frame.top + frame.height / 2 - area.top - node.clientHeight / 2));
    })).toBeLessThanOrEqual(2);
    await expect.poll(() => page.getByTestId('design-review-canvas').evaluate(node => {
      node.scrollTop = 100;
      return { overflow: node.scrollHeight > node.clientHeight, canScroll: node.scrollTop > 0 };
    })).toEqual({ overflow: true, canScroll: true });
    await page.getByRole('button', { name: 'Fit width' }).click();
    await page.getByTestId('design-review-zoom').click();
    await page.getByTestId('design-review-canvas').evaluate(node => { node.scrollTop = 0; });
    const ambiguous = await request.post(`${url}/context`, { headers: world.authHeaders(poToken),
      data: sourceSelection(await source(detail), 'duplicated', 'A') });
    expect(ambiguous.status(), await ambiguous.text()).toBe(400);
    const selection = sourceSelection(await source(first), 'project.heading', 'Project mockup');
    const stale = await request.post(`${url}/context`, { headers: world.authHeaders(poToken),
      data: { ...selection, visual_context: { ...selection.visual_context, file_sha256: '0'.repeat(64) } } });
    expect(stale.status(), await stale.text()).toBe(409);
    const forbidden = await request.post(`${url}/context`, { headers: world.authHeaders(outsiderToken), data: selection });
    expect([403, 404]).toContain(forbidden.status());

    // A heading without data-design-id is still attachable using the verified path in the source DOM.
    await page.getByTestId('design-review-mode').click();
    const heading = frame.getByRole('heading', { name: 'Detail mockup' });
    await heading.hover();
    const outline = frame.locator('[data-hgsdlc-outline="hover"]');
    await expect(outline).toBeVisible();
    await expect.poll(async () => {
      const bounds = await heading.evaluate(node => node.getBoundingClientRect().toJSON());
      const highlight = await outline.evaluate(node => node.getBoundingClientRect().toJSON());
      return ['x', 'y', 'width', 'height'].every(key => Math.abs(bounds[key] - highlight[key]) < 1);
    }).toBe(true);
    const addHtmlComment = frame.getByRole('button', { name: /^(Add comment|Добавить комментарий)$/i });
    await expect(addHtmlComment).toHaveCSS('background-color', imageColor);
    await addHtmlComment.click();
    await page.getByTestId('gate-comment-body').fill('EXCLUDE_VISUAL');
    const fallbackSaved = page.waitForResponse(response => new URL(response.url()).pathname === url && response.request().method() === 'POST');
    await page.getByTestId('gate-comment-save').click();
    const fallback = await data<VisualComment>(await fallbackSaved);
    await expect(page.getByTestId('gate-comment-body')).toBeHidden();
    expect(fallback.visual_context.element_path).toMatch(/^\d+(\.\d+)*$/);
    expect(fallback.visual_context.element_id).toBeUndefined();
    expect(fallback.visual_context.quote).toBe('Detail mockup');

    await open(first);
    await page.getByTestId('design-review-mode').click();
    await frame.getByRole('heading', { name: 'Project mockup' }).click();
    const modal = page.getByRole('dialog');
    await expect(modal.getByText('Element', { exact: true })).toBeVisible();
    await expect(modal.getByText('<h1>', { exact: true })).toBeVisible();
    await expect(modal.getByText('project.heading', { exact: true })).toBeVisible();
    await expect(modal.getByText('Project mockup', { exact: true })).toBeVisible();
    await expect(modal).not.toContainText(first);
    await expect(modal.getByRole('combobox')).toHaveCount(0);
    await expect(page.getByTestId('gate-comment-body')).toHaveValue('');
    await page.getByTestId('gate-comment-body').fill('INCLUDE_VISUAL update heading');
    const sent = page.waitForResponse(response => new URL(response.url()).pathname === url && response.request().method() === 'POST');
    await page.getByTestId('gate-comment-save').click();
    const response = await sent;
    const comment = await data<VisualComment>(response);
    expect(comment).toMatchObject({ context_type: 'VISUAL', author_username: owner,
      body: 'INCLUDE_VISUAL update heading', visual_context: { element_id: 'project.heading', quote: 'Project mockup',
        file_sha256: selection.visual_context.file_sha256 } });
    expect(comment.visual_context.point.x).toBeGreaterThanOrEqual(0);
    expect(comment.visual_context.point.x).toBeLessThanOrEqual(1);
    expect(comment.visual_context.point.y).toBeGreaterThanOrEqual(0);
    expect(comment.visual_context.point.y).toBeLessThanOrEqual(1);
    const payload = response.request().postDataJSON();
    const replay = await data<VisualComment>(await request.post(url, { headers: world.authHeaders(poToken), data: payload }));
    expect(replay.id).toBe(comment.id);
    expect(await comments()).toHaveLength(3);
    await console.replyToComment(comment.id, 'INCLUDE_REPLY');
    await expect.poll(async () => (await comments()).find(entry => entry.id === comment.id)?.replies.map(reply => reply.body)).toContain('INCLUDE_REPLY');
    await page.reload();
    await review.click();
    await open(svg);
    const savedImageMarker = page.locator(`[data-hgsdlc-marker="${imageComment.id}"]`);
    await expect(savedImageMarker).toBeVisible();
    await savedImageMarker.hover();
    const markerCard = page.getByTestId('design-review-marker-card');
    await expect(markerCard).toContainText('Review the entire logo');
    await markerCard.hover();
    await expect(markerCard.getByRole('button', { name: 'Delete', exact: true })).toBeEnabled();
    await page.mouse.move(0, 0);
    await expect(page.getByTestId('design-review-marker-card')).toHaveCount(0);
    await page.getByRole('button', { name: 'Discussion history' }).click();
    await page.getByRole('link', { name: /logo\.svg/ }).click();
    await expect(savedImageMarker).toBeVisible();
    await open(first);
    const savedMarker = frame.locator(`[data-hgsdlc-marker="${comment.id}"]`);
    await expect(savedMarker).toHaveCount(1);
    await expect(savedMarker).not.toHaveAttribute('title');
    await savedMarker.hover();
    await expect(markerCard).toContainText('INCLUDE_VISUAL update heading');
    await expect(markerCard.getByRole('button', { name: 'Delete', exact: true })).toHaveCount(2);
    await expect(markerCard.locator(`[data-comment-id="${comment.id}"]`)
      .getByRole('button', { name: 'Delete', exact: true })).toBeDisabled();
    await expect(markerCard).toContainText('INCLUDE_REPLY');
    await page.mouse.move(0, 0);
    await expect(page.getByTestId('design-review-marker-card')).toHaveCount(0);
    const removable = await data<VisualComment>(await request.post(url, {
      headers: world.authHeaders(poToken), data: { ...payload, client_request_id: randomUUID(), body: 'DELETE_VISUAL' },
    }));
    const removableMarker = frame.locator(`[data-hgsdlc-marker="${removable.id}"]`);
    await removableMarker.hover();
    await expect(markerCard).toContainText('DELETE_VISUAL');
    await markerCard.hover();
    await markerCard.getByRole('button', { name: 'Delete', exact: true }).click();
    await expect(removableMarker).toHaveCount(0);
    await expect.poll(async () => (await comments()).some(entry => entry.id === removable.id)).toBe(false);
    const drawer = await console.openRework();
    await expect(drawer.locator('.gate-rework-comment-row').filter({ hasText: 'DELETE_VISUAL' })).toHaveCount(0);
    await expect(drawer.getByRole('checkbox', { name: /INCLUDE_VISUAL/ })).toBeChecked();
    await expect(drawer.locator('.gate-rework-comment-row').getByRole('button', { name: 'Delete', exact: true })).toHaveCount(0);
    await console.includeReworkBranch('EXCLUDE_VISUAL', false);
    const preview = await console.reworkPreview();
    expect(preview).toContain('INCLUDE_VISUAL');
    expect(preview).toContain('INCLUDE_REPLY');
    expect(preview).toContain("XPath: //*[@data-design-id='project.heading']");
    expect(preview).toContain('Review the entire logo');
    expect(preview).not.toContain('EXCLUDE_VISUAL');
    expect(preview).not.toContain('DELETE_VISUAL');
    expect(preview).not.toContain(owner);
    // This deterministic command is intentionally unchanged; the catalog journey checks agent Rework output.
    await console.confirmRework();
    await expect(page).toHaveURL(new RegExp(`run-console.*runId=${world.runId}`));
    const next = await world.waitForGate(current => !!current && current.gate_id !== gateId, 60_000);
    expect(await comments()).toHaveLength(3);
    expect((await comments()).find(entry => entry.id === comment.id)?.replies).toHaveLength(1);
    await console.open(world.runId!, next, 'human_approval');
    await console.approve('Approve project mockups');
    await world.waitForStatus('completed');
  } finally {
    await context.close();
    if (world.runId) await world.cancelRun().catch(() => undefined);
  }
});

test('untrusted registered Run HTML cannot reach host or network, but supports safe local navigation and comments', async ({ browser, request }) => {
  test.setTimeout(120_000);
  const world = new World(request);
  const { owner, poToken, profile } = await prepare(world, 'design-review-security');
  const run = await data<{ run_id: string }>(await request.post(`/api/projects/${world.projectId}/launch-profiles/${profile.id}/runs`, {
    headers: world.authHeaders(poToken, world.idempotent()), data: { feature_request: 'Review untrusted source', expected_resource_version: profile.resource_version },
  }));
  world.runId = run.run_id;
  const context = await browser.newContext({ storageState: await world.userStorageStatePath(owner) });
  try {
    const gateId = await world.waitForGate('human_approval', 60_000);
    const page = await context.newPage();
    await page.addInitScript(() => { localStorage.setItem('hg-theme-mode', 'dark'); });
    const unsafeRequests: string[] = [];
    page.on('request', req => { if (/visual-review\.invalid|security-preview-probe/.test(req.url())) unsafeRequests.push(req.url()); });
    const console = new GateConsole(page);
    await page.goto(`/#/gates-inbox?search=${world.runId}`);
    await expect(page.locator('html')).toHaveAttribute('data-theme', 'dark');
    await page.getByTestId('gates-inbox-row').and(page.locator(`[data-gate-id="${gateId}"]`)).click();
    await expect(page).toHaveURL(new RegExp(`gateId=${gateId}`));
    const path = '.hgsdlc/nodes/produce/attempt-1/index.html';
    await page.getByRole('radio', { name: /^(Artifacts|Артефакты)$/ }).locator('..').click();
    await page.getByTitle(path, { exact: true }).and(page.getByRole('button')).click();
    const frame = page.frameLocator('[data-testid="design-review-frame"]');
    await expect(frame.getByRole('heading', { name: 'Untrusted preview' })).toBeVisible();
    await expect(page.getByTestId('design-review-frame')).toHaveAttribute('sandbox', 'allow-scripts');
    await frame.getByText('External link').click();
    await frame.getByText('Host link').click();
    await frame.getByText('Submit sample').click();
    await expect(frame.getByRole('heading', { name: 'Untrusted preview' })).toBeVisible();
    await frame.getByRole('link', { name: 'Placeholder link' }).click();
    await expect(frame.getByRole('heading', { name: 'Untrusted preview' })).toBeVisible();
    expect(await frame.locator('html').evaluate(() => location.href)).toBe('about:srcdoc');
    await frame.getByRole('link', { name: 'Local section' }).click();
    await expect.poll(() => frame.locator('html').evaluate(() => location.href)).toBe('about:srcdoc#local-section');
    await expect(frame.getByRole('heading', { name: 'Section target' })).toBeVisible();
    await frame.getByRole('link', { name: 'Placeholder link' }).click();
    expect(await frame.locator('html').evaluate(() => location.href)).toBe('about:srcdoc#local-section');
    await frame.getByText('Second screen').click();
    await expect(frame.getByRole('heading', { name: 'Safe destination' })).toBeVisible();
    await page.getByTestId('design-review-mode').click();
    await page.getByTestId('design-review-mode').blur();
    await frame.getByRole('heading', { name: 'Safe destination' }).hover();
    const addComment = frame.getByRole('button', { name: 'Add comment' });
    await expect.poll(async () => {
      const buttonColors = await page.getByTestId('design-review-mode').evaluate(node => {
        const style = getComputedStyle(node);
        return [style.backgroundColor, style.color];
      });
      const plusColors = await addComment.evaluate(node => {
        const style = getComputedStyle(node);
        return [style.backgroundColor, style.color];
      });
      return buttonColors.every((color, index) => color === plusColors[index]);
    }).toBe(true);
    await addComment.click();
    await page.getByTestId('gate-comment-body').fill('Clarify safe destination');
    const url = `/api/runtime/gates/${gateId}/review-comments`;
    const saved = page.waitForResponse(response => new URL(response.url()).pathname === url && response.request().method() === 'POST');
    await page.getByTestId('gate-comment-save').click();
    const comment = await data<VisualComment>(await saved);
    expect(comment).toMatchObject({ context_type: 'VISUAL', visual_context: { element_id: 'security.second', quote: 'Safe destination' },
      artifact_context: { workspace_path: '.hgsdlc/nodes/produce/attempt-1/second.html' } });
    await page.getByTestId('design-review-edit').click();
    // The existing comment marker covers the center of the heading.
    await frame.getByRole('heading', { name: 'Safe destination' }).click({ position: { x: 8, y: 8 } });
    await expect(page.getByTestId('design-review-properties')).toBeVisible();
    await page.getByRole('textbox', { name: 'New value' }).fill('Updated destination');
    await expect(frame.getByRole('heading', { name: 'Updated destination' })).toBeVisible();
    const changed = page.waitForResponse(response => new URL(response.url()).pathname === url && response.request().method() === 'POST');
    await page.getByTestId('gate-comment-save').click();
    expect(await data<VisualComment>(await changed)).toMatchObject({
      visual_context: { element_id: 'security.second', quote: 'Safe destination',
        operation: { type: 'replace_text', old: 'Safe destination', new: 'Updated destination' } },
    });
    await expect(frame.getByRole('heading', { name: 'Updated destination' })).toBeVisible();
    expect(unsafeRequests).toEqual([]);
    await console.approve('Approve safe preview');
    await expect(page).toHaveURL(/gates-inbox/);
    await world.waitForStatus('completed');
  } finally {
    await context.close();
    if (world.runId) await world.cancelRun().catch(() => undefined);
  }
});
