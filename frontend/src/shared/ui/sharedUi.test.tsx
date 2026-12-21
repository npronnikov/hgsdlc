// Слитный сьют: 2 исходных файлов (рецепт merge-suites v2 + канонический мок-харнесс).

import { beforeEach, describe, expect, it, vi } from 'vitest';
import { configureNotifications, message, registerNotificationApi } from './notifications';
import { render, waitFor } from '@testing-library/react';
import { MermaidBlock } from './MermaidBlock';
import { i18n } from '@shared/i18n';
import { ApiRequestError } from '@shared/api/request';
import { toRussianError } from '@shared/lib/errorMessages';

const notificationSpies = vi.hoisted(() => ({
  staticSuccess: vi.fn(),
  staticInfo: vi.fn(),
  staticWarning: vi.fn(),
  staticError: vi.fn(),
  staticConfig: vi.fn(),
}));
const renderMock = vi.hoisted(() => vi.fn());

vi.mock('antd', () => ({
  App: { useApp: () => ({ notification: {} }) },
  notification: {
    success: notificationSpies.staticSuccess,
    info: notificationSpies.staticInfo,
    warning: notificationSpies.staticWarning,
    error: notificationSpies.staticError,
    config: notificationSpies.staticConfig,
  },
}));
vi.mock('mermaid', () => ({
  default: {
    initialize: vi.fn(),
    setParseErrorHandler: vi.fn(),
    render: (...args: unknown[]) => renderMock(...args),
  },
}));

describe('notifications.test', () => {
/**
 * Перенос frontend/src/ui/notifications.test.jsx + актуализация под
 * дословный порт v1 (notifications.ts повторяет контракт v1):
 *   - success/error получают заголовок из DEFAULT_TITLES ('Success'/'Error');
 *   - warning перенаправляется в info-вариант (как в v1: openNotification('info', ...));
 *   - formatErrorMessage нормализует whitespace, не дублирует fallback-префикс
 *     и усекает тремя точками '...'.
 */

describe('notifications adapter', () => {
  beforeEach(() => {
    notificationSpies.staticSuccess.mockReset();
    notificationSpies.staticInfo.mockReset();
    notificationSpies.staticWarning.mockReset();
    notificationSpies.staticError.mockReset();
    notificationSpies.staticConfig.mockReset();
    registerNotificationApi(null as never);
  });

  it('routes success notifications through success variant with a Success heading', () => {
    message.success('Saved');

    expect(notificationSpies.staticSuccess).toHaveBeenCalledWith({
      message: 'Success',
      description: 'Saved',
    });
  });

  it('routes warning to the info variant (v1: warning → info) and info directly', () => {
    message.warning({ content: 'Heads up', duration: 7, key: 'warn-1' });
    message.info('Details');

    // warning → info; info не имеет записи в DEFAULT_TITLES, поэтому heading = undefined.
    expect(notificationSpies.staticInfo).toHaveBeenNthCalledWith(1, {
      message: undefined,
      description: 'Heads up',
      duration: 7,
      key: 'warn-1',
    });
    expect(notificationSpies.staticInfo).toHaveBeenNthCalledWith(2, {
      message: undefined,
      description: 'Details',
    });
    expect(notificationSpies.staticWarning).not.toHaveBeenCalled();
  });

  it('routes error notifications through error variant with an Error heading', () => {
    message.error({ content: 'Failed to save', duration: 9, key: 'err-1' });

    expect(notificationSpies.staticError).toHaveBeenCalledWith({
      message: 'Error',
      description: 'Failed to save',
      duration: 9,
      key: 'err-1',
    });
  });

  it('formats error notifications from an Error instance', () => {
    message.errorFrom(
      new Error('Version conflict detected while saving the latest draft revision'),
      'Failed to save draft',
    );

    expect(notificationSpies.staticError).toHaveBeenCalledWith({
      message: 'Error',
      description: 'Failed to save draft: Version conflict detected while saving the latest draft revision',
    });
  });

  it('truncates long reasons with three dots and falls back cleanly when reason is absent', () => {
    message.errorFrom(
      new Error('A'.repeat(140)),
      'Failed to start run',
    );
    message.errorFrom(null, 'Failed to load gate');

    expect(notificationSpies.staticError).toHaveBeenNthCalledWith(1, {
      message: 'Error',
      description: `${'Failed to start run: '}${'A'.repeat(100)}...`,
    });
    expect(notificationSpies.staticError).toHaveBeenNthCalledWith(2, {
      message: 'Error',
      description: 'Failed to load gate',
    });
  });

  it('does not duplicate the fallback prefix when the reason already repeats it', () => {
    message.errorFrom(
      new Error('Failed to save draft: resource_version mismatch'),
      'Failed to save draft',
    );

    expect(notificationSpies.staticError).toHaveBeenCalledWith({
      message: 'Error',
      description: 'Failed to save draft: resource_version mismatch',
    });
  });

  it('registers global config and prefers the runtime api after bootstrap', () => {
    const runtimeSuccess = vi.fn();
    const runtimeInfo = vi.fn();
    const runtimeError = vi.fn();

    configureNotifications({
      placement: 'top',
      showProgress: true,
      pauseOnHover: true,
      maxCount: 5,
    });
    registerNotificationApi({
      success: runtimeSuccess,
      info: runtimeInfo,
      error: runtimeError,
    } as never);

    expect(notificationSpies.staticConfig).toHaveBeenCalledWith({
      placement: 'top',
      showProgress: true,
      pauseOnHover: true,
      maxCount: 5,
    });

    message.success({ content: 'Configured', key: 'ok-1' });
    message.error('Broken');

    expect(runtimeSuccess).toHaveBeenCalledWith({
      message: 'Success',
      description: 'Configured',
      key: 'ok-1',
    });
    expect(runtimeError).toHaveBeenCalledWith({
      message: 'Error',
      description: 'Broken',
    });
    expect(notificationSpies.staticSuccess).not.toHaveBeenCalled();
    expect(notificationSpies.staticInfo).not.toHaveBeenCalled();
    expect(notificationSpies.staticError).not.toHaveBeenCalled();
  });

  it('extracts and trims .message from a plain object (v1 parity)', () => {
    message.errorFrom(
      { message: '  Version conflict detected while saving the latest draft revision  ' },
      'Failed to save draft',
    );
    expect(notificationSpies.staticError).toHaveBeenCalledWith({
      message: 'Error',
      description: 'Failed to save draft: Version conflict detected while saving the latest draft revision',
    });
  });

  it('renders multi-error validation lists with a count and bullets, mapping items through toRussianError', () => {
    message.errorFrom(
      {
        message: 'validation_error: Duplicate node id: a',
        errors: ['Duplicate node id: a', 'Unreachable node: b'],
      },
      'Failed to save Flow',
    );

    expect(notificationSpies.staticError).toHaveBeenCalledWith({
      message: 'Error',
      description: 'Failed to save Flow (2):\n• Duplicate node ID: a\n• Unreachable node: b',
      style: { whiteSpace: 'pre-line' },
    });
  });

  it('names a refusal with a known server code in the language of the interface, not with the server text', async () => {
    // ответ 503 GlobalExceptionHandler.handleJournalUnavailable: текст сервера — английский и с кодом
    const refusal = new ApiRequestError(
      'audit_journal_unavailable: The operation is rejected: the activity journal is unavailable and cannot record it. Try again later.',
      'audit_journal_unavailable', [], 503,
    );
    const previousLanguage = i18n.language;
    try {
      await i18n.changeLanguage('ru');
      message.errorFrom(refusal, 'Не удалось изменить настройки журнала действий');
      expect(notificationSpies.staticError).toHaveBeenLastCalledWith({
        message: 'Ошибка',
        description: 'Не удалось изменить настройки журнала действий: Журнал действий недоступен, поэтому операция не выполнена. Повторите попытку позже.',
      });
      await i18n.changeLanguage('en');
      message.errorFrom(refusal, 'Failed to save the user');
      expect(notificationSpies.staticError).toHaveBeenLastCalledWith({
        message: 'Error',
        description: 'Failed to save the user: The activity journal is unavailable, so the operation was not performed. Try again later.',
      });
    } finally {
      await i18n.changeLanguage(previousLanguage);
    }
  });

  it('keeps the code and the text of the server for a refusal it has no phrase for', () => {
    message.errorFrom(new ApiRequestError('conflict: Run is already stopping', 'conflict', [], 409), 'Failed to cancel run');

    expect(notificationSpies.staticError).toHaveBeenLastCalledWith({
      message: 'Error',
      description: 'Failed to cancel run: conflict: Run is already stopping',
    });
  });

  it('maps FlowValidator items that previously fell through to raw English onto flowEditor.val* keys', () => {
    message.errorFrom(
      {
        errors: ['failure_node_id is required', 'AI node requires routing_type: n1'],
      },
      'Failed to save Flow',
    );

    expect(notificationSpies.staticError).toHaveBeenCalledWith({
      message: 'Error',
      description: 'Failed to save Flow (2):\n• failure_node_id is not set.\n• AI node requires routing_type: n1',
      style: { whiteSpace: 'pre-line' },
    });
  });

  it('caps the error list at 10 entries with a remainder marker', () => {
    const errors = Array.from({ length: 12 }, (_, i) => `Error ${i + 1}`);
    message.errorFrom({ errors }, 'Failed to save Flow');

    const shown = errors.slice(0, 10).map((item) => `• ${item}`);
    expect(notificationSpies.staticError).toHaveBeenCalledWith({
      message: 'Error',
      description: `Failed to save Flow (12):\n${shown.join('\n')}\n… +2`,
      style: { whiteSpace: 'pre-line' },
    });
  });

  it('keeps the single-error format when the list has one entry', () => {
    message.errorFrom(
      { message: 'validation_error: Duplicate node id: a', errors: ['Duplicate node id: a'] },
      'Failed to save Flow',
    );

    expect(notificationSpies.staticError).toHaveBeenCalledWith({
      message: 'Error',
      description: 'Failed to save Flow: validation_error: Duplicate node id: a',
    });
  });
});
});

it.each([
  ['multirepository project path must use alias:path: docs/Project Name Is Required.md',
    'multirepository project path must use alias:path: docs/Project Name Is Required.md',
    'путь к проекту в мультирепозитории должен использовать alias:path: docs/Project Name Is Required.md'],
  ['file too large: scripts/проверка.sh (max 300 KiB)',
    'File scripts/проверка.sh exceeds the 300 KiB limit.',
    'Файл scripts/проверка.sh превышает лимит 300 КиБ.'],
  ['file too large: docs/one\u2028two\u2029.txt (max 300 KiB)',
    'File docs/one\u2028two\u2029.txt exceeds the 300 KiB limit.',
    'Файл docs/one\u2028two\u2029.txt превышает лимит 300 КиБ.'],
  ['Invalid flow_yaml: line 3, column 1',
    'Check the flow YAML near line 3, column 1.',
    'Проверьте YAML сценария около строки 3, столбца 1.'],
  ['Invalid flow_yaml: document exceeds the limit of 3145728 code points',
    'The YAML document exceeds the limit of 3145728 Unicode code points.',
    'Документ YAML превышает лимит в 3145728 кодовых точек Unicode.'],
  ['Invalid flow_yaml: check YAML syntax',
    'Check the flow YAML syntax.', 'Проверьте синтаксис YAML сценария.'],
  ['Failed to parse frontmatter YAML: line 4, column 1',
    'Check the frontmatter YAML near line 4, column 1.',
    'Проверьте YAML в frontmatter около строки 4, столбца 1.'],
  ["Frontmatter block must end with '---'",
    'Start and end the frontmatter with a line containing --- only.',
    'Начните и завершите frontmatter строкой, содержащей только ---.'],
  ['Skill draft is locked after publication request',
    'The draft is locked by a publication request.',
    'Черновик заблокирован заявкой на публикацию.'],
])('localizes catalog validation in English and Russian for %s', async (reason, en, ru) => {
  const previousLanguage = i18n.language;
  try {
    await i18n.changeLanguage('en');
    expect(toRussianError(`validation_error: ${reason}`)).toBe(en);
    await i18n.changeLanguage('ru');
    expect(toRussianError(`validation_error: ${reason}`)).toBe(ru);
  } finally {
    await i18n.changeLanguage(previousLanguage);
  }
});

describe('MermaidBlock.test', () => {
// В v2 MermaidBlock делает динамический import('mermaid') и берёт module.default.


describe('MermaidBlock', () => {
  it('рендерит SVG, полученный от mermaid.render', async () => {
    renderMock.mockResolvedValue({
      svg: '<svg data-testid="mermaid-svg"></svg>',
      bindFunctions: undefined,
    });
    const { container } = render(<MermaidBlock chart="graph TD; A-->B;" />);
    await waitFor(() => {
      expect(container.querySelector('[data-testid="mermaid-svg"]')).not.toBeNull();
    });
  });

  it('показывает локальную ошибку без падения компонента при синтаксической ошибке', async () => {
    renderMock.mockRejectedValue(new Error('Parse error: syntax error in text'));
    const { container } = render(<MermaidBlock chart="not a diagram" />);
    await waitFor(() => {
      expect(container.querySelector('.human-gate-mermaid-error-text')).not.toBeNull();
      expect(container.querySelector('.human-gate-mermaid-error-text')).toHaveTextContent(
        /Mermaid syntax error/i,
      );
    });
  });
});
});
