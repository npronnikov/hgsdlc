import { execFileSync } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { mkdtempSync, mkdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { expect, test } from '@playwright/test';
import { World } from '../fixtures/api-world';

const here = dirname(fileURLToPath(import.meta.url));

function addCatalogEntry(root: string, kind: string, id: string, fileName: string, content: string, agent: string): void {
  const dir = join(root, kind, id, '1.0');
  mkdirSync(dir, { recursive: true });
  writeFileSync(join(dir, fileName), content);
  writeFileSync(join(dir, 'metadata.yaml'), [
    `entity_type: ${kind === 'flows' ? 'flow' : kind === 'skills' ? 'skill' : 'subagent'}`,
    `id: ${id}`,
    'version: "1.0"',
    `canonical_name: ${id}@1.0`,
    `display_name: ${id}`,
    `coding_agent: ${agent}`,
    'team_code: Demo',
    'platform_code: BACK',
    'scope: organization',
    'lifecycle_status: active',
  ].join('\n') + '\n');
}

test('catalog: imports a pinned local Git snapshot of Flow, Skill and Subagent without network', async ({ request }) => {
  const world = new World(request);
  const root = mkdtempSync(join(tmpdir(), 'hgsdlc-catalog-e2e-'));
  const suffix = randomUUID().slice(0, 8);
  const flowId = `journey-flow-${suffix}`;
  const skillId = `journey-skill-${suffix}`;
  const subagentId = `journey-subagent-${suffix}`;

  try {
    const sourceFlow = readFileSync(resolve(here, '../fixtures/flows/ai-stub.yaml'), 'utf8');
    const flow = sourceFlow
      .replace(/^id:.*$/m, `id: ${flowId}`)
      .replace(/^canonical_name:.*$/m, `canonical_name: ${flowId}@1.0`)
      .replace(/^version:.*$/m, 'version: "1.0"')
      .replace('    routing_type: static\n',
        `    routing_type: static\n    skill_refs: [${skillId}@1.0]\n    subagent_refs: [${subagentId}@1.0]\n`);
    const skill = readFileSync(resolve(here, '../../../docs/aidlc/skills/generate-visual-form/1.0/SKILL.md'), 'utf8');
    const subagent = `---\nname: ${subagentId}\ndescription: Review an E2E file\n---\nReview qa/journey-note.txt and report the result.\n`;
    addCatalogEntry(root, 'flows', flowId, 'FLOW.yaml', flow, 'claude');
    addCatalogEntry(root, 'skills', skillId, 'SKILL.md', skill, 'claude');
    addCatalogEntry(root, 'subagents', subagentId, `${subagentId}.md`, subagent, 'claude');
    execFileSync('git', ['init', '-q', root]);
    execFileSync('git', ['-C', root, 'branch', '-M', 'main']);
    execFileSync('git', ['-C', root, 'add', '.']);
    execFileSync('git', ['-C', root, '-c', 'user.name=E2E', '-c', 'user.email=e2e@hgsdlc', 'commit', '-qm', 'catalog snapshot']);
    const sha = execFileSync('git', ['-C', root, 'rev-parse', 'HEAD'], { encoding: 'utf8' }).trim();
    expect(sha).toMatch(/^[0-9a-f]{40}$/);

    const repoUrl = `file://localhost${root}`;
    const configured = await request.put('/api/settings/catalog', {
      headers: world.authHeaders(),
      data: { catalog_repo_url: repoUrl, catalog_default_branch: 'main', catalog_verify_checksum: false },
    });
    expect(configured.ok(), await configured.text()).toBe(true);
    const settings = await request.get('/api/settings/runtime', { headers: world.authHeaders() });
    const settingsBody = (await settings.json()) as { data?: { catalog_repo_url: string; workspace_root: string } };
    expect(settingsBody.data?.catalog_repo_url).toBe(repoUrl);
    expect(settingsBody.data?.workspace_root).not.toBe('/tmp/workspace');

    for (let pull = 0; pull < 2; pull += 1) {
      const repaired = await request.put('/api/settings/catalog/repair', {
        headers: world.authHeaders(),
        data: { mode: 'pull_remote' },
      });
      expect(repaired.ok(), await repaired.text()).toBe(true);
      const body = (await repaired.json()) as { data?: { status?: string; errors?: unknown[] } };
      expect(body.data?.status).toBe('completed');
      expect(body.data?.errors).toEqual([]);
    }

    const skills = await world.querySkills({ codingAgent: 'claude', search: skillId });
    const subagents = await world.querySubagents({ codingAgent: 'claude', search: subagentId });
    const flowsResponse = await request.get(`/api/flows/query?search=${flowId}`, { headers: world.authHeaders() });
    expect(flowsResponse.ok()).toBe(true);
    const flowsBody = (await flowsResponse.json()) as { data?: { items?: { flow_id: string; status: string }[] } };
    expect(skills.filter((item) => item.skill_id === skillId)).toHaveLength(1);
    expect(subagents.filter((item) => item.subagent_id === subagentId)).toHaveLength(1);
    expect(flowsBody.data?.items?.filter((item) => item.flow_id === flowId)).toHaveLength(1);
    expect(skills[0]?.status).toBe('published');
    expect(subagents[0]?.status).toBe('published');
    expect(flowsBody.data?.items?.[0]?.status).toBe('published');

    await world.withProject();
    world.flowCanonicalName = `${flowId}@1.0`;
    await world.launchRun();
    await world.waitForStatus('completed', 60_000);
    const audit = await world.listAudit();
    expect(JSON.stringify(audit)).toContain(`${skillId}@1.0`);
    expect(JSON.stringify(audit)).toContain(`${subagentId}@1.0`);
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});
