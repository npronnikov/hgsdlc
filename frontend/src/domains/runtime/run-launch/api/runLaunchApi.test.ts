import { beforeEach, describe, expect, it, vi } from 'vitest';

const mocks = vi.hoisted(() => ({ postRun: vi.fn() }));

vi.mock('@domains/runtime/lib', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@domains/runtime/lib')>();
  return { ...actual, postRun: mocks.postRun };
});

import { createRun, fileToBase64 } from './runLaunchApi';
import type { RunLaunchFormValues } from '../model';

function decodeBase64(value: string): string {
  return atob(value);
}

describe('fileToBase64', () => {
  it('round-trips a real File through base64 without the data-URL prefix', async () => {
    const file = new File(['hello attachments'], 'spec.md');

    const encoded = await fileToBase64(file);

    expect(encoded).not.toContain(',');
    expect(decodeBase64(encoded)).toBe('hello attachments');
  });

  it('encodes UTF-8 bytes for non-ASCII content', async () => {
    const file = new File(['привет'], 'notes.txt');

    const encoded = await fileToBase64(file);

    expect(new TextDecoder().decode(Uint8Array.from(decodeBase64(encoded), (c) => c.charCodeAt(0))))
      .toBe('привет');
  });
});

describe('createRun user_files payload', () => {
  let capturedBody: Record<string, unknown> | undefined;

  beforeEach(() => {
    vi.clearAllMocks();
    capturedBody = undefined;
    mocks.postRun.mockImplementation((body: Record<string, unknown>) => {
      capturedBody = body;
      return Promise.resolve({ run_id: 'run-1' });
    });
  });

  it('launches without a per-run webhook selection', async () => {
    await createRun({
      values: { project_id: 'project-1', feature_request: 'Do work' },
      selectedFlowCanonical: 'flow@1.0',
      launchFlow: null,
      project: null,
      aliasMapping: {},
    });

    expect(capturedBody).not.toHaveProperty('outbound_hooks');
  });

  it('preserves local publication mode in the launch request', async () => {
    await createRun({
      values: { project_id: 'project-1', feature_request: 'Analyze sources', publish_mode: 'local' },
      selectedFlowCanonical: 'flow@1.0',
      launchFlow: null,
      project: null,
      aliasMapping: {},
    });

    expect(capturedBody?.publish_mode).toBe('local');
  });

  it('sends PR publication without a commit strategy', async () => {
    await createRun({
      values: { project_id: 'project-1', feature_request: 'Do work', publish_mode: 'pr' },
      selectedFlowCanonical: 'flow@1.0',
      launchFlow: null,
      project: null,
      aliasMapping: {},
    });

    expect(capturedBody?.publish_mode).toBe('pr');
    expect(capturedBody).not.toHaveProperty('pr_commit_strategy');
  });

  it('sends name and non-empty base64 content per file', async () => {
    const values = {
      project_id: 'project-1',
      feature_request: 'Do work',
      user_files: [{ uid: 'u1', name: 'spec.md', originFileObj: new File(['file body'], 'spec.md') }],
    } as RunLaunchFormValues;

    await createRun({
      values,
      selectedFlowCanonical: 'flow@1.0',
      launchFlow: null,
      project: null,
      aliasMapping: {},
    });

    expect(mocks.postRun).toHaveBeenCalledTimes(1);
    const userFiles = (capturedBody?.user_files ?? []) as {
      name: string;
      content_base64: string;
    }[];
    expect(userFiles).toHaveLength(1);
    expect(userFiles[0]?.name).toBe('spec.md');
    expect(userFiles[0]?.content_base64).toMatch(/^[A-Za-z0-9+/]+={0,2}$/);
    expect(decodeBase64(userFiles[0]?.content_base64 ?? '')).toBe('file body');
  });

  it('sends an empty user_files list when the form carries no files', async () => {
    const values = {
      project_id: 'project-1',
      feature_request: 'Do work',
    } as RunLaunchFormValues;

    await createRun({
      values,
      selectedFlowCanonical: 'flow@1.0',
      launchFlow: null,
      project: null,
      aliasMapping: {},
    });

    expect(capturedBody?.user_files).toEqual([]);
  });
});
