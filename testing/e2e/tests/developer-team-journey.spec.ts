import { randomUUID } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';
import { ProjectsPage } from '../pages/ProjectsPage';
import { RunConsolePage } from '../pages/RunConsolePage';

const here = dirname(fileURLToPath(import.meta.url));

test('developer journey: new team creates catalog parts, launches a Flow and completes rework', async ({ browser, request }) => {
  test.setTimeout(180_000);
  const world = new World(request);
  const tag = randomUUID().slice(0, 8);
  const teamA = `Journey A ${tag}`;
  const teamB = `Journey B ${tag}`;
  const devA = `journey_dev_a_${tag}`;
  const devB = `journey_dev_b_${tag}`;
  const configurator = `journey_config_${tag}`;
  const projectName = `Journey project ${tag}`;
  const skillId = `journey-review-${tag}`;
  const subagentId = `journey-agent-${tag}`;
  const flowId = `journey-rework-${tag}`;
  const password = `e2e-${randomUUID()}`;
  let configuratorToken = '';

  await test.step('Fresh stand has one Default Team; admin creates two teams and DEV accounts', async () => {
    const teams = await world.listTeams();
    expect(teams.filter((team) => team.name === 'Default Team')).toHaveLength(1);
    await world.withNewTeam(teamA);
    const teamAId = world.teamId;
    await world.withNewTeam(teamB);
    const teamBId = world.teamId;
    await world.withUser({ username: devA, password, teamRole: 'DEV', teamId: teamAId });
    await world.withUser({ username: devB, password, teamRole: 'DEV', teamId: teamBId });
    await world.withUser({ username: configurator, password, globalRole: 'FLOW_CONFIGURATOR' });
    configuratorToken = await world.userToken(configurator);
    world.teamId = teamAId;
    expect((await world.listTeams()).find((team) => team.id === teamAId)?.name).toBe(teamA);
  });

  await test.step('Admin configures local SCM and a project in team A', async () => {
    await world.withProject({ name: projectName, teamId: world.teamId });
    const project = (await world.listProjects()).find((item) => item.id === world.projectId);
    expect(project?.team_id).toBe(world.teamId);
    expect(project?.repositories?.[0]?.repo_url).toMatch(/^file:\/\/localhost/);
  });

  await test.step('Configurator creates a team Skill, Subagent and published Flow from repository sources', async () => {
    const skillMarkdown = readFileSync(
      resolve(here, '../../../docs/aidlc/skills/generate-visual-form/1.0/SKILL.md'), 'utf8',
    );
    await world.withSkill(skillId, {
      publish: true, teamCode: teamA, skillKind: 'analysis', skillMarkdown, actorToken: configuratorToken,
    });
    await world.withSubagent(subagentId, {
      publish: true,
      teamCode: teamA,
      definitionContent: `---\nname: ${subagentId}\ndescription: Review the generated files\n---\nCheck src/review/Alpha.txt and report the result.\n`,
      actorToken: configuratorToken,
    });
    expect((await world.querySkills({ search: skillId })).find((item) => item.skill_id === skillId)?.status).toBe('published');
    expect((await world.querySubagents({ search: subagentId })).find((item) => item.subagent_id === subagentId)?.status).toBe('published');

    const source = readFileSync(resolve(here, '../fixtures/flows/gate-rework.yaml'), 'utf8');
    const flowYaml = source
      .replace(/^id:.*$/m, `id: ${flowId}`)
      .replace(/^canonical_name:.*$/m, `canonical_name: ${flowId}@0.1`)
      .replace('    routing_type: static\n',
        `    routing_type: static\n    skill_refs: [${skillId}@0.1]\n    subagent_refs: [${subagentId}@0.1]\n    mcp_refs: [demo-ticket]\n`);
    const saved = await request.post(`/api/flows/${flowId}/save`, {
      headers: world.authHeaders(configuratorToken, world.idempotent()),
      data: {
        flow_id: flowId,
        coding_agent: 'claude',
        team_code: teamA,
        platform_code: 'BACK',
        tags: ['journey'],
        scope: 'team',
        lifecycle_status: 'active',
        flow_yaml: flowYaml,
        publish: true,
        release: false,
        resource_version: 0,
      },
    });
    expect(saved.ok(), await saved.text()).toBe(true);
    world.flowCanonicalName = `${flowId}@0.1`;
  });

  const tokenA = await world.userToken(devA);
  const tokenB = await world.userToken(devB);

  await test.step('DEV connects a project MCP server and resolves the Flow preflight', async () => {
    const preflightData = {
      project_id: world.projectId,
      flow_canonical_name: world.flowCanonicalName,
      debug_mode: false,
    };
    const before = await request.post('/api/runs/mcp-preflight', {
      headers: world.authHeaders(tokenA), data: preflightData,
    });
    expect(before.ok(), await before.text()).toBe(true);
    expect(await before.text()).toContain('demo-ticket');

    const config = JSON.parse(readFileSync(resolve(here, '../../tools/mcp-server/project-config.json'), 'utf8'));
    const created = await request.post(`/api/projects/${world.projectId}/mcp-servers`, {
      headers: world.authHeaders(tokenA),
      data: {
        canonical_name: 'demo-ticket',
        description: 'E2E demo ticket tools',
        enabled: true,
        config,
      },
    });
    expect(created.ok(), await created.text()).toBe(true);
    const after = await request.post('/api/runs/mcp-preflight', {
      headers: world.authHeaders(tokenA), data: preflightData,
    });
    expect(after.ok(), await after.text()).toBe(true);
    const afterBody = (await after.json()) as { data?: unknown[] };
    expect(afterBody.data).toEqual([]);
  });

  await test.step('DEV sees the team project, while another team cannot access its project or Run', async () => {
    const own = await request.get(`/api/projects/${world.projectId}`, { headers: world.authHeaders(tokenA) });
    const other = await request.get(`/api/projects/${world.projectId}`, { headers: world.authHeaders(tokenB) });
    expect(own.ok()).toBe(true);
    expect([403, 404]).toContain(other.status());
    // Catalog read access is global even for scope=team; the role boundary is on editing.
    const catalog = await request.get(`/api/subagents/query?search=${subagentId}`, {
      headers: world.authHeaders(tokenB),
    });
    expect(catalog.ok()).toBe(true);
    expect(await catalog.text()).toContain(subagentId);

    const context = await browser.newContext({ storageState: await world.userStorageStatePath(devA) });
    try {
      const page = await context.newPage();
      const projects = new ProjectsPage(page);
      await projects.open();
      await expect(projects.cardByName(projectName)).toBeVisible();
    } finally {
      await context.close();
    }
  });

  await test.step('DEV launches the published Flow, requests rework and approves the next attempt', async () => {
    const launched = await request.post('/api/runs', {
      headers: world.authHeaders(tokenA, world.idempotent()),
      data: {
        project_id: world.projectId,
        flow_canonical_name: world.flowCanonicalName,
        feature_request: `Review the two files for ${tag}`,
        publish_mode: 'local',
        ai_session_mode: 'isolated_attempt_sessions',
        debug_mode: false,
      },
    });
    expect(launched.ok(), await launched.text()).toBe(true);
    const launchBody = (await launched.json()) as { data?: { run_id?: string } };
    world.runId = launchBody.data?.run_id ?? null;
    expect(world.runId).toBeTruthy();
    const firstGate = await world.waitForGate('human_approval', 60_000);
    await world.requestRework({ instruction: `Check Alpha.txt again for ${tag}`, actorToken: tokenA });
    await expect.poll(async () => (await world.listAudit()).some((event) => event.event_type === 'gate_rework_requested'))
      .toBe(true);
    const secondGate = await world.waitForGate('human_approval', 60_000);
    expect(secondGate).not.toBe(firstGate);
    await world.approve('Reviewed after rework', tokenA);
    await world.waitForStatus('completed', 60_000);
    const blocked = await request.get(`/api/runs/${world.runId}`, { headers: world.authHeaders(tokenB) });
    expect([403, 404]).toContain(blocked.status());

    const context = await browser.newContext({ storageState: await world.userStorageStatePath(devA) });
    try {
      const page = await context.newPage();
      await new RunConsolePage(page).open(world.runId!);
      await expect(new RunConsolePage(page).statusBadge()).toHaveText('Completed');
    } finally {
      await context.close();
    }
  });
});
