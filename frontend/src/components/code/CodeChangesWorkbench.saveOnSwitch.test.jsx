import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent, waitFor, act } from '@testing-library/react';
import { Modal } from 'antd';
import CodeChangesWorkbench from './CodeChangesWorkbench.jsx';

vi.mock('@monaco-editor/react', () => ({
  __esModule: true,
  default: ({ value, onChange }) => (
    <textarea data-testid="editor" value={value ?? ''} onChange={(e) => onChange && onChange(e.target.value)} />
  ),
  DiffEditor: () => <div data-testid="diff-editor" />,
}));
vi.mock('../../theme/ThemeContext.jsx', () => ({ useThemeMode: () => ({ isDark: false }) }));
vi.mock('../../utils/monacoTheme.js', () => ({ configureMonacoThemes: () => {}, getMonacoThemeName: () => 'vs' }));

function makeDs() {
  return {
    fullTree: false,
    loadChanges: vi.fn().mockResolvedValue({
      changes: [
        { path: 'a.js', status: 'modified' },
        { path: 'b.js', status: 'modified' },
      ], files_changed: 2, diff_base: 'HEAD',
    }),
    loadDiff: vi.fn().mockResolvedValue({ patch: '', original_content: 'x', modified_content: 'x' }),
    loadFile: vi.fn().mockResolvedValue({ content: 'x', hash: 'H1', language: 'javascript' }),
    saveFile: vi.fn().mockResolvedValue({ hash: 'H2' }),
  };
}

describe('CodeChangesWorkbench save-on-switch (direct-save)', () => {
  let confirmSpy;
  beforeEach(() => { confirmSpy = vi.spyOn(Modal, 'confirm'); });
  // Modal.confirm рендерит в собственный root, приаттаченный к document.body — RTL's
  // cleanup() его не трогает, поэтому модалки из предыдущих тестов остаются в DOM и ломают
  // getByRole/findByRole в следующих (найдено несколько кнопок с одинаковым именем).
  afterEach(() => { Modal.destroyAll(); });

  it('в direct-save при переходе с dirty-файлом показывает Modal.confirm', async () => {
    const ds = makeDs();
    render(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} />);
    // открыть a.js и сделать правку
    fireEvent.click(await screen.findByText('a.js'));
    fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
    fireEvent.change(await screen.findByTestId('editor'), { target: { value: 'EDITED' } });
    // переключиться на b.js → должен появиться confirm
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

    ds.loadDiff.mockClear();
    ds.loadFile.mockClear();
    const config = confirmSpy.mock.calls.at(-1)[0];
    // Cancel — ничего не открываем, остаёмся на a.js.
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

    const config = confirmSpy.mock.calls.at(-1)[0];
    expect(typeof config.onOk).toBe('function');
    await config.onOk();

    // save() вызывает saveFile на текущем (a.js) файле.
    expect(ds.saveFile).toHaveBeenCalledWith('a.js', expect.objectContaining({ content: 'EDITED' }));
    // после сохранения — открываем target (b.js) диффом (changeStatus для b.js есть в changes).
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

    // Никакого saveFile — правки отброшены, не сохранены.
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('b.js'));
    expect(ds.saveFile).not.toHaveBeenCalled();
  });

  it('save-failure: onOk НЕ переходит к target и не теряет буфер (модалка/dirty-файл остаются)', async () => {
    // Клик по реальной DOM-кнопке "Сохранить" тоже сработал бы (проверено вручную), но заставил
    // бы antd's ActionButton прогнать нашу reject-промису через собственный internal
    // `.then(success, fail => ... return Promise.reject(e))` (см.
    // node_modules/antd/lib/_util/ActionButton.js) — что рождает процесс-левел unhandled
    // rejection (известный antd-паттерн, ссылка на issue #6183 в их же коде) и валит `vitest run`
    // (exit code 1) даже когда все assertions зелёные. Вызываем config.onOk() напрямую — это
    // реальный проп, который antd передаёт в кнопку (не тестовый hook), и это ровно то, что
    // делает handlePromiseOnOk изнутри при клике.
    const ds = makeDs();
    ds.saveFile.mockRejectedValueOnce(new Error('conflict: stale'));
    render(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} />);
    fireEvent.click(await screen.findByText('a.js'));
    fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
    fireEvent.change(await screen.findByTestId('editor'), { target: { value: 'EDITED' } });
    fireEvent.click(await screen.findByText('b.js'));
    await waitFor(() => expect(confirmSpy).toHaveBeenCalled());

    ds.loadDiff.mockClear();
    ds.loadFile.mockClear();

    const config = confirmSpy.mock.calls.at(-1)[0];
    await act(async () => {
      await expect(config.onOk()).rejects.toBeUndefined();
    });

    // saveFile был вызван (попытка сохранить a.js), но упал — буфер и saveError остаются (не
    // теряем правку), target не открывается (навигация абортится).
    expect(ds.saveFile).toHaveBeenCalledWith('a.js', expect.objectContaining({ content: 'EDITED' }));
    expect(ds.loadDiff).not.toHaveBeenCalledWith('b.js');
    expect(ds.loadFile).not.toHaveBeenCalledWith('b.js');
  });
});
