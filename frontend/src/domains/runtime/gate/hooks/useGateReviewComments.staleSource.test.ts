import { act, renderHook, waitFor } from '@testing-library/react';
import { afterEach, expect, it, vi } from 'vitest';
import type { FileSelectionContext } from '@domains/runtime/code';
import type { CreateGateReviewCommentRequest, GateReviewComment } from '../model/commentTypes';
import { commentFixture } from '../testing/commentFixtures';
import { activeReviewFixture } from '../testing/reviewFixtures';
import { useGateReviewComments } from './useGateReviewComments';

afterEach(() => vi.unstubAllGlobals());

it.each(['human_approval', 'human_input'] as const)(
  'preserves and rebinds a stale artifact draft through the API transport on %s',
  async gateKind => {
    const selection: FileSelectionContext = {
      contextType: 'RUN_ARTIFACT', sourceKey: 'gate:gate-1', diffSide: 'HEAD',
      artifactContext: { workspace_path: '.hgsdlc/report.md', content_sha256: 'a'.repeat(64) },
      range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4 },
      selectedText: 'old',
    };
    let saved: GateReviewComment[] = [];
    // Keep gateApi and apiRequest real so the conflict envelope is decoded as in the browser.
    vi.stubGlobal('fetch', vi.fn(async (_url: RequestInfo | URL, options?: RequestInit) => {
      if (options?.method !== 'POST') return Response.json({ status: 'ok', data: saved });
      const body = JSON.parse(String(options.body)) as CreateGateReviewCommentRequest;
      if (body.artifact_context?.content_sha256 !== 'b'.repeat(64)) {
        return Response.json({ status: 'error', error: {
          code: 'conflict', message: 'STALE_ARTIFACT_SOURCE: Source changed; refresh and select current text',
        } }, { status: 409 });
      }
      const comment = commentFixture({
        context_type: 'RUN_ARTIFACT', artifact_context: body.artifact_context,
        repository_alias: null, file_path: null, diff_side: null, base_sha: null, head_sha: null,
        range: body.range, selected_text: body.selected_text, body: body.body,
        client_request_id: body.client_request_id,
      });
      saved = [comment];
      return Response.json({ status: 'ok', data: comment });
    }));
    const { result } = renderHook(() => useGateReviewComments({
      gateId: 'gate-1', enabled: true, canSend: true, onSourceRefresh: async () => true,
      review: gateKind === 'human_approval' ? activeReviewFixture() : null,
      input: gateKind === 'human_input'
        ? { gate_id: 'gate-1', phase: 'AWAITING_INPUT', permissions: { can_comment: true } } : undefined,
    }));
    await waitFor(() => expect(result.current.loading).toBe(false));
    act(() => { result.current.open(selection); result.current.setBody('preserved feedback'); });

    await act(async () => { await result.current.save(); });

    expect(result.current.sourceConflict).toBe(true);
    expect(result.current.conflict).toBe(false);
    expect(result.current.canCreateReply).toBe(true);
    expect(result.current.draft?.body).toBe('preserved feedback');
    expect(result.current.draft?.context.selectedText).toBe('old');

    await act(async () => { await result.current.rebindSource(); });
    expect(result.current.rebinding).toBe(true);
    act(() => result.current.open({ ...selection,
      artifactContext: { ...selection.artifactContext, content_sha256: 'b'.repeat(64) }, selectedText: 'new',
    }));
    expect(result.current.draft?.body).toBe('preserved feedback');
    await act(async () => { await result.current.save(); });

    expect(result.current.draft).toBeNull();
    expect(result.current.comments).toHaveLength(1);
    expect(result.current.comments[0]).toMatchObject({
      body: 'preserved feedback', selected_text: 'new',
      artifact_context: { workspace_path: '.hgsdlc/report.md', content_sha256: 'b'.repeat(64) },
    });
  },
);

it.each([
  { status: 400, message: 'Selection does not match Source', sourceFailure: true },
  { status: 404, message: 'File not found: .hgsdlc/report.md', sourceFailure: true },
  { status: 400, message: 'Nonempty body is required', sourceFailure: false },
  { status: 404, message: 'Gate not found', sourceFailure: false },
  { status: 403, message: 'Access denied', sourceFailure: false },
])('distinguishes artifact source failure from other rejections: $message', async ({ status, message, sourceFailure }) => {
  vi.stubGlobal('fetch', vi.fn(async (_url: RequestInfo | URL, options?: RequestInit) => options?.method === 'POST'
    ? Response.json({ status: 'error', error: { code: status === 400 ? 'validation_error' : 'not_found',
      message } }, { status })
    : Response.json({ status: 'ok', data: [] })));
  const { result } = renderHook(() => useGateReviewComments({ gateId: 'gate-1', enabled: true,
    review: activeReviewFixture(), canSend: true, onSourceRefresh: async () => true }));
  await waitFor(() => expect(result.current.loading).toBe(false));
  act(() => { result.current.open({ contextType: 'RUN_ARTIFACT', sourceKey: 'gate:gate-1', diffSide: 'HEAD',
    artifactContext: { workspace_path: '.hgsdlc/report.md', content_sha256: 'a'.repeat(64) },
    range: { startLineNumber: 1, startColumn: 1, endLineNumber: 1, endColumn: 4 }, selectedText: 'old' });
  result.current.setBody('preserved feedback'); });
  await act(async () => { await result.current.save(); });
  expect(result.current.sourceConflict).toBe(sourceFailure);
  expect(result.current.canRetry).toBe(false);
  await act(async () => { await result.current.rebindSource(); });
  expect(result.current.rebinding).toBe(sourceFailure);
  expect(result.current.draft?.body).toBe('preserved feedback');
});
