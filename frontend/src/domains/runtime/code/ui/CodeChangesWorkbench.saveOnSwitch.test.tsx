import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import type { MockInstance } from 'vitest';
import { render, screen, fireEvent, waitFor, act } from '@testing-library/react';
import { Modal } from 'antd';
import { CodeChangesWorkbench } from './CodeChangesWorkbench';
import type { DataSourceAdapter } from '../model/types';

vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({
    value,
    onChange,
  }: {
    value?: string;
    onChange?: (v: string) => void;
  }) => (
    <textarea
      data-testid="editor"
      value={value ?? ''}
      onChange={(e) => onChange && onChange(e.target.value)}
    />
  ),
  DiffEditor: () => <div data-testid="diff-editor" />,
}));

vi.mock('@shared/index', () => ({
  useThemeMode: () => ({ isDark: false }),
  configureMonacoThemes: () => {},
  getMonacoThemeName: () => 'vs',
}));

function makeDs(): DataSourceAdapter {
  return {
    fullTree: false,
    loadChanges: vi.fn().mockResolvedValue({
      changes: [
        { path: 'a.js', status: 'modified' },
        { path: 'b.js', status: 'modified' },
      ],
      files_changed: 2,
      diff_base: 'HEAD',
    }),
    loadDiff: vi.fn().mockResolvedValue({ patch: '', original_content: 'x', modified_content: 'x' }),
    loadFile: vi.fn().mockResolvedValue({ content: 'x', hash: 'H1', language: 'javascript' }),
    saveFile: vi.fn().mockResolvedValue({ hash: 'H2' }),
  } as DataSourceAdapter;
}

describe('CodeChangesWorkbench save-on-switch (direct-save)', () => {
  let confirmSpy: MockInstance;
  beforeEach(() => {
    confirmSpy = vi.spyOn(Modal, 'confirm');
  });
  // Modal.confirm рендерит в собственный root, приаттаченный к document.body — RTL's
  // cleanup() его не трогает, поэтому модалки из предыдущих тестов остаются в DOM и ломают
  // getByRole/findByRole в следующих (найдено несколько кнопок с одинаковым именем).
  afterEach(() => {
    Modal.destroyAll();
  });

  it('в direct-save при переходе с dirty-файлом показывает Modal.confirm', async () => {
    const ds = makeDs();
    render(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} />);
    fireEvent.click(await screen.findByText('a.js'));
    fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
    fireEvent.change(await screen.findByTestId('editor'), { target: { value: 'EDITED' } });
    fireEvent.click(await screen.findByText('b.js'));
    await waitFor(() => expect(confirmSpy).toHaveBeenCalled());
  });

  it('в buffered-режиме (гейт) confirm НЕ показывается', async () => {
    const ds = makeDs();
    render(<CodeChangesWorkbench dataSource={ds} editMode="buffered" showFullTree={false} />);
    fireEvent.click(await screen.findByText('a.js'));
    fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
    fireEvent.change(await screen.findByTestId('editor'), { target: { value: 'EDITED' } });
    fireEvent.click(await screen.findByText('b.js'));
    // дать промису прокрутиться
    await new Promise((r) => setTimeout(r, 0));
    expect(confirmSpy).not.toHaveBeenCalled();
  });

  it('Cancel: файл остаётся прежним, target не открывается', async () => {
    const ds = makeDs();
    render(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} />);
    fireEvent.click(await screen.findByText('a.js'));
    fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
    fireEvent.change(await screen.findByTestId('editor'), { target: { value: 'EDITED' } });
    fireEvent.click(await screen.findByText('b.js'));
    await waitFor(() => expect(confirmSpy).toHaveBeenCalled());

    vi.mocked(ds.loadDiff).mockClear();
    vi.mocked(ds.loadFile).mockClear();
    const config = confirmSpy.mock.calls.at(-1)![0] as {
      onCancel?: () => void;
    };
    if (typeof config.onCancel === 'function') config.onCancel();
    await new Promise((r) => setTimeout(r, 0));
    expect(ds.loadDiff).not.toHaveBeenCalledWith('b.js');
    expect(ds.loadFile).not.toHaveBeenCalledWith('b.js');
    expect(ds.saveFile).not.toHaveBeenCalled();
  });

  it('OK (Сохранить): вызывает wb.save(), затем открывает целевой файл', async () => {
    const ds = makeDs();
    render(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} />);
    fireEvent.click(await screen.findByText('a.js'));
    fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
    fireEvent.change(await screen.findByTestId('editor'), { target: { value: 'EDITED' } });
    fireEvent.click(await screen.findByText('b.js'));
    await waitFor(() => expect(confirmSpy).toHaveBeenCalled());

    const config = confirmSpy.mock.calls.at(-1)![0] as { onOk?: () => Promise<void> };
    expect(typeof config.onOk).toBe('function');
    await config.onOk!();

    expect(ds.saveFile).toHaveBeenCalledWith(
      'a.js',
      expect.objectContaining({ content: 'EDITED' }),
    );
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('b.js'));
  });

  it('Отменить правки (discard): клик по реальной кнопке зовёт wb.revert(), затем открывает целевой файл без сохранения', async () => {
    const ds = makeDs();
    render(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} />);
    fireEvent.click(await screen.findByText('a.js'));
    fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
    fireEvent.change(await screen.findByTestId('editor'), { target: { value: 'EDITED' } });
    fireEvent.click(await screen.findByText('b.js'));
    await waitFor(() => expect(confirmSpy).toHaveBeenCalled());

    // Modal.confirm рендерит контент (включая нашу кнопку "Отменить правки") в portal внутри
    // document.body — testing-library `screen` его видит. Кликаем по РЕАЛЬНОЙ DOM-кнопке,
    // а не programmatic-полю конфига (production-код больше не выставляет такое поле).
    const discardButton = await screen.findByRole('button', { name: /отменить правки/i });
    fireEvent.click(discardButton);

    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('b.js'));
    expect(ds.saveFile).not.toHaveBeenCalled();
  });

  it('save-failure: onOk НЕ переходит к target и не теряет буфер (модалка/dirty-файл остаются)', async () => {
    const ds2 = makeDs();
    vi.mocked(ds2.saveFile!).mockRejectedValueOnce(new Error('conflict: stale'));
    render(<CodeChangesWorkbench dataSource={ds2} editMode="direct-save" showFullTree={false} />);
    fireEvent.click(await screen.findByText('a.js'));
    fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
    fireEvent.change(await screen.findByTestId('editor'), { target: { value: 'EDITED' } });
    fireEvent.click(await screen.findByText('b.js'));
    await waitFor(() => expect(confirmSpy).toHaveBeenCalled());

    vi.mocked(ds2.loadDiff).mockClear();
    vi.mocked(ds2.loadFile).mockClear();

    const config = confirmSpy.mock.calls.at(-1)![0] as { onOk?: () => Promise<void> };
    await act(async () => {
      await expect(config.onOk!()).rejects.toBeUndefined();
    });

    expect(ds2.saveFile).toHaveBeenCalledWith('a.js', expect.objectContaining({ content: 'EDITED' }));
    expect(ds2.loadDiff).not.toHaveBeenCalledWith('b.js');
    expect(ds2.loadFile).not.toHaveBeenCalledWith('b.js');
  });
});
