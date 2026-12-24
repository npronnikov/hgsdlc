import { expect } from '@playwright/test';
import { test } from '../../fixtures/assistant-test';
import { World } from '../../fixtures/api-world';
import { AssistantConsole } from '../../pages/AssistantConsole';
import { RunConsolePage } from '../../pages/RunConsolePage';
import { TESTIDS } from '../../../../frontend/src/shared/testids/testids';
import { chooseAntSelectOption } from '../../lib/antd';
import { GateCheck, verifyGateHistory } from '../../lib/gate-ask';
import { randomUUID } from 'node:crypto';

/**
 * Основной сценарий чата с агентом-заглушкой. В CI используется профиль
 * `e2e` и StubAcpRuntimeAdapter.
 *
 * В редакторе flow панель открывается справа, доступны поле и отправка. Полный ход тут
 * не делается — regular (page-context) чат не застаблен: AssistantAcpSessionStore
 * сам спавнит реальный CLI агента (bash -lc), мимо StubAcpRuntimeAdapter. Этот
 * путь покрывают shelved real-agent specs (e2e/shelved/assistant-real-agent/).
 *
 * gate-ask (полный ход): ран с AI-нодой доходит до approval-гейта. На run-странице
 * панель больше не переключается целиком в gate-режим — селектор чатов виден
 * всегда, а живой гейт это авто-выбранная строка группы «Run gates» (виртуальная,
 * пока нет разговора: label = node_id гейта). Оператор спрашивает → canned-ответ
 * стаба непустой и персистится в чате гейта. GateAskService идёт через
 * StubAcpRuntimeAdapter.executeAskTurn; ему достаточно STUB_SESSION_ID на AI-ноде,
 * чтобы resolveAskSessionContext нашёл upstream-сессию.
 */
test('assistant: чат есть и работает — flow-editor UI + gate-ask ход', async ({ page, request }) => {
  const world = new World(request);
  const assistant = new AssistantConsole(page);
  let flowId = '';
  let gateId = '';
  const question = `Что было изменено в этом ране? ${randomUUID()}`;
  let reply = '';

  await test.step('Дано: создан проект и flow ai-gate-smoke', async () => {
    await world.withProject();
    await world.importFlow('ai-gate-smoke');
    flowId = (world.flowCanonicalName ?? '').split('@')[0];
  });

  await test.step('В редакторе flow ассистент занимает правую часть экрана', async () => {
    await page.goto(`/#/flows/${flowId}`);
    await assistant.open();
    const panel = assistant.panel();
    await expect(page.getByTestId(TESTIDS.assistant.divider)).toBeVisible();
    await expect(page.getByTestId(TESTIDS.assistant.input)).toBeVisible();
    const content = (await page.locator('.hg-content').boundingBox())!;
    const sidebar = (await panel.boundingBox())!;
    expect(content.x + content.width).toBeLessThan(sidebar.x);
    const inset = await page.locator('.hg-content').evaluate(el => parseFloat(getComputedStyle(el).paddingLeft));
    expect(sidebar.x + sidebar.width + inset).toBe(page.viewportSize()!.width);
    await expect(page.getByTestId(TESTIDS.assistant.send)).toBeVisible();
    await assistant.close();
  });

  await test.step('И когда ран дошёл до approval-гейта — селектор чатов виден, гейт-строка авто-выбрана, ход отвечает', async () => {
    await world.launchRun();
    await world.waitForGate('human_approval', 60000);
    gateId = await world.currentGateId();
    await new RunConsolePage(page).open(world.runId!);
    await assistant.open();
    await expect(page.getByTestId(TESTIDS.assistant.divider)).toBeVisible();
    await expect(page.getByTestId(TESTIDS.assistant.convoSelect)).toBeVisible();
    const sessionSelect = page.getByTestId(TESTIDS.assistant.sessionSelect);
    await expect(sessionSelect).toBeVisible({ timeout: 15000 });
    await chooseAntSelectOption(page, sessionSelect, 'ai-refine');
    reply = await assistant.askGate(gateId, question);
    expect(reply.trim().length, 'ответ ассистента непустой').toBeGreaterThan(0);
  });

  await test.step('Тогда гейт-строка видна в группе Run gates селектора, ход персистирован в чате гейта', async () => {
    await assistant.openConversations();
    await expect(
      page.locator('.ant-select-dropdown .ant-select-item-option', {
        hasText: /approval-review|Ревью работы агента/,
      }),
    ).toBeVisible();
    await page.keyboard.press('Escape');

    const history = new GateCheck(`GET /api/gates/${gateId}/chat`, 10000);
    history.stage = 'history-request';
    const res = await request.get(`/api/gates/${gateId}/chat`, {
      headers: world.authHeaders(), timeout: history.remaining(),
    }).catch((error: Error) => { throw history.error(error.message.split('\n')[0]); });
    await verifyGateHistory(res, gateId, question, reply);
  });
});
