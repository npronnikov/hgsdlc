import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import GateChat from './GateChat.jsx';

const base = {
  open: true, onClose: vi.fn(), history: [], input: '', onInputChange: vi.fn(),
  loading: false, onSend: vi.fn(), bottomRef: { current: null },
};

describe('GateChat', () => {
  it('рендерит историю сообщений', () => {
    render(<GateChat {...base} history={[
      { id: '1', role: 'user', content: 'Q?' },
      { id: '2', role: 'agent', content: 'A.' },
    ]} />);
    expect(screen.getByText('Q?')).toBeInTheDocument();
    expect(screen.getByText('A.')).toBeInTheDocument();
  });

  it('рендерит markdown только для agent-сообщений', () => {
    render(<GateChat {...base} history={[
      { id: '1', role: 'user', content: '**user bold**' },
      { id: '2', role: 'agent', content: '**agent bold**\n\n- item' },
    ]} />);

    expect(screen.getByText('**user bold**')).toBeInTheDocument();
    expect(screen.getByText('agent bold').tagName).toBe('STRONG');
    expect(screen.getByText('item').tagName).toBe('LI');
    expect(document.body.querySelectorAll('strong')).toHaveLength(1);
  });

  it('показывает fallback вместо пустого agent-сообщения', () => {
    render(<GateChat {...base} history={[
      { id: '1', role: 'agent', content: '   ' },
    ]} />);

    expect(screen.getByText(
      'Ask agent cannot modify files from this chat. Use Request Rework or Human Takeover to change files.',
    )).toBeInTheDocument();
  });

  it('Send зовёт onSend когда есть непустой ввод', () => {
    const onSend = vi.fn();
    render(<GateChat {...base} input="hi" onSend={onSend} />);
    fireEvent.click(screen.getByRole('button', { name: /send/i }));
    expect(onSend).toHaveBeenCalled();
  });

  it('Send задизейблен на пустом вводе', () => {
    render(<GateChat {...base} input="" />);
    expect(screen.getByRole('button', { name: /send/i })).toBeDisabled();
  });

  it('Ctrl+Enter вызывает onSend', () => {
    const onSend = vi.fn();
    render(<GateChat {...base} input="hi" onSend={onSend} />);
    fireEvent.keyDown(screen.getByPlaceholderText(/Ask about the changes/i), { key: 'Enter', ctrlKey: true });
    expect(onSend).toHaveBeenCalled();
  });

  it('показывает capacity notice с retry-кнопкой', () => {
    const onRetry = vi.fn();
    render(<GateChat {...base} input="hi" capacityNotice="Agent is busy. Try again in a few seconds." onRetry={onRetry} />);

    expect(screen.getByText('Agent is busy. Try again in a few seconds.')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /retry/i }));
    expect(onRetry).toHaveBeenCalled();
  });

  it('показывает модели, пришедшие из ACP runtime', () => {
    render(<GateChat
      {...base}
      model="acp-gpt"
      modelOptions={[
        { model_id: 'acp-gpt', name: 'ACP GPT', description: 'reported by runtime' },
      ]}
    />);

    expect(screen.getByText('ACP GPT')).toBeInTheDocument();
    expect(screen.queryByText('qwen3-coder')).not.toBeInTheDocument();
  });
});
