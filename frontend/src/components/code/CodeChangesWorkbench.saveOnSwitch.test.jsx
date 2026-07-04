import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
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

  it('Отменить правки (discard): вызывает wb.revert(), затем открывает целевой файл без сохранения', async () => {
    const ds = makeDs();
    render(<CodeChangesWorkbench dataSource={ds} editMode="direct-save" showFullTree={false} />);
    fireEvent.click(await screen.findByText('a.js'));
    fireEvent.click(await screen.findByRole('radio', { name: /^source$/i }));
    fireEvent.change(await screen.findByTestId('editor'), { target: { value: 'EDITED' } });
    fireEvent.click(await screen.findByText('b.js'));
    await waitFor(() => expect(confirmSpy).toHaveBeenCalled());

    const config = confirmSpy.mock.calls.at(-1)[0];
    // Discard-обработчик передаётся через кастомный footer/`onCancel`-вариант реализации.
    // Ищем его либо как выделенное поле (discard-подобное имя), либо как второй footer-button
    // onClick — реализация подскажет форму; тест обращается к config.discard/onDiscard.
    const discardFn = config.discard || config.onDiscard;
    expect(typeof discardFn).toBe('function');
    await discardFn();

    // Никакого saveFile — правки отброшены, не сохранены.
    expect(ds.saveFile).not.toHaveBeenCalled();
    await waitFor(() => expect(ds.loadDiff).toHaveBeenCalledWith('b.js'));
  });
});
