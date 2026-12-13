import { fireEvent, render, screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import { AppLogsSection } from './AppLogsSection';

// Секция state-less: стрим и follow-tail полностью заменены заглушками — тест
// проверяет только отображение (контент/disabled/jump/trimmed).
const streamState = vi.hoisted(() => ({
  content: '',
  status: 'connecting' as 'connecting' | 'live' | 'reconnecting' | 'disabled',
  trimmedBytes: 0,
}));
const followingState = vi.hoisted(() => ({
  onMount: vi.fn(),
  showJump: false,
  scrollbarWidth: 0,
  jumpToLatest: vi.fn(),
}));

vi.mock('../hooks/useAppLogStream', () => ({
  useAppLogStream: () => streamState,
}));
vi.mock('@shared/index', async () => {
  const actual = await vi.importActual<typeof import('@shared/index')>('@shared/index');
  return { ...actual, useMonacoLogFollowing: () => followingState };
});

// Monaco в jsdom не грузится (loader тянет бандл из CDN) — рендерим значение.
// Локальный monaco-бандл в jsdom не грузим: гейт обёрток открывается сразу
vi.mock('@shared/lib/monacoBootstrap', () => ({
  ensureMonaco: () => Promise.resolve({}),
  isMonacoReady: () => true,
}));
vi.mock('@monaco-editor/react', () => ({
  default: ({ value }: { value: string }) => <div data-testid="app-logs-monaco">{value}</div>,
}));

describe('AppLogsSection', () => {
  beforeEach(() => {
    Object.assign(streamState, { content: '', status: 'connecting', trimmedBytes: 0 });
    Object.assign(followingState, { showJump: false, scrollbarWidth: 0 });
    followingState.jumpToLatest.mockReset();
  });

  it('renders the streamed content', () => {
    streamState.content = 'INFO ru.hgd.sdlc.RunStepService - step done\n';
    streamState.status = 'live';

    render(<AppLogsSection monacoTheme="vs" />);

    expect(screen.getByTestId('app-logs-monaco')).toHaveTextContent('RunStepService');
    expect(screen.queryByText('Application logs are disabled')).not.toBeInTheDocument();
    expect(screen.queryByTestId('app-logs-jump')).not.toBeInTheDocument();
    expect(screen.queryByText(/log tail/)).not.toBeInTheDocument();
  });

  it('distinguishes connecting, reconnecting and an empty log', () => {
    const { rerender } = render(<AppLogsSection monacoTheme="vs" />);
    expect(screen.getByRole('status')).toHaveTextContent('Connecting to the log stream');
    streamState.status = 'reconnecting';
    rerender(<AppLogsSection monacoTheme="vs" />);
    expect(screen.getByRole('status')).toHaveTextContent('Reconnecting to the log stream');
    streamState.status = 'live';
    rerender(<AppLogsSection monacoTheme="vs" />);
    expect(screen.getByRole('status')).toHaveTextContent('No log entries yet');
  });

  it('shows a disabled alert instead of the viewer', () => {
    streamState.status = 'disabled';

    render(<AppLogsSection monacoTheme="vs" />);

    expect(screen.getByText('Application logs are disabled')).toBeInTheDocument();
    expect(screen.getByText(/File logging is not configured/)).toBeInTheDocument();
    expect(screen.queryByTestId('app-logs-monaco')).not.toBeInTheDocument();
  });

  it('shows the jump button only while the view is scrolled up and jumps on click', () => {
    streamState.content = 'line\n';
    streamState.status = 'live';

    const { rerender } = render(<AppLogsSection monacoTheme="vs" />);
    expect(screen.queryByTestId('app-logs-jump')).not.toBeInTheDocument();

    followingState.showJump = true;
    rerender(<AppLogsSection monacoTheme="vs" />);
    const jump = screen.getByTestId('app-logs-jump');
    expect(jump).toHaveTextContent('Jump to latest');

    fireEvent.click(jump);
    expect(followingState.jumpToLatest).toHaveBeenCalledTimes(1);
  });

  it('marks a client-side trimmed tail with the trimmed size', () => {
    streamState.content = 'tail\n';
    streamState.status = 'live';
    streamState.trimmedBytes = 2048;

    render(<AppLogsSection monacoTheme="vs" />);

    expect(
      screen.getByText('Showing the log tail (2.0 KB trimmed) — older lines are unavailable.'),
    ).toBeInTheDocument();
  });
});
