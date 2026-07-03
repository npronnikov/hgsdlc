import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { createRunCodeDataSource } from './runCodeDataSource.js';

describe('runCodeDataSource.loadRaw', () => {
  const runId = 'run-1';
  let fetchMock;

  beforeEach(() => {
    localStorage.setItem('authToken', 'TOKEN123');
    fetchMock = vi.fn();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    localStorage.removeItem('authToken');
    vi.unstubAllGlobals();
  });

  it('делает прямой fetch с Bearer-токеном и возвращает blob', async () => {
    const blob = new Blob(['binary-bytes'], { type: 'image/png' });
    fetchMock.mockResolvedValue({
      ok: true,
      status: 200,
      blob: () => Promise.resolve(blob),
    });

    const ds = createRunCodeDataSource(runId);
    const result = await ds.loadRaw('assets/logo.png');

    expect(fetchMock).toHaveBeenCalledWith(
      '/api/runs/run-1/file/raw?path=assets%2Flogo.png',
      expect.objectContaining({
        headers: expect.objectContaining({ Authorization: 'Bearer TOKEN123' }),
      }),
    );
    expect(result).toBe(blob);
  });

  it('бросает ошибку при не-ok ответе', async () => {
    fetchMock.mockResolvedValue({
      ok: false,
      status: 404,
      text: () => Promise.resolve('not_found: File not found'),
    });

    const ds = createRunCodeDataSource(runId);
    await expect(ds.loadRaw('missing.png')).rejects.toThrow(/not_found/);
  });
});
