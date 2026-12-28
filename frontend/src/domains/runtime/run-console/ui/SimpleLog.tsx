import { useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Button, Segmented } from 'antd';
import { ArrowUpOutlined, CodeOutlined } from '@ant-design/icons';
import { MonacoEditor } from '@shared/ui/MonacoEditor';
import { useMonacoLogFollowing, configureMonacoThemes, getMonacoThemeName, useThemeMode } from '@shared/index';
import { CopyOutput, NodeLogJumpControl, READONLY_MONACO_VIEWER_OPTIONS } from '@domains/runtime/run-detail';
import { useLogSnapshot } from '../hooks/useSimpleRun';
import { logRows } from '../model/simpleRun';

export type LogView = 'hidden' | 'tail' | 'full';

interface Props {
  run: string;
  attempt: string;
  ai: boolean;
  active: boolean;
  view: LogView;
  onViewChange: (view: LogView) => void;
  onDenied?: (error: unknown) => void;
}

export function SimpleLog({ run, attempt, ai, active, view, onViewChange, onDenied }: Props) {
  const { t } = useTranslation();
  const expanded = view === 'full';
  const [source, setSource] = useState('stdout');
  const { data, full, error, refresh } = useLogSnapshot(run, attempt, source, expanded, active, onDenied);
  const rows = view === 'tail' ? logRows(data?.content ?? '') : [];
  const lines = data?.lines ?? 0;
  const showEditor = expanded && lines > 0 && !error;
  const { isDark } = useThemeMode();
  const toStart = useRef<() => void>();
  const identity = JSON.stringify([run, attempt, source, expanded]);
  const { onMount, showJump, jumpToLatest, focusEditor, scrollbarWidth } = useMonacoLogFollowing(data?.content ?? '', {
    identity, followWhile: data?.running,
  });
  return <section className="simple-log simple-output" data-testid="simple-log">
    <div className="simple-row">
      <strong><CodeOutlined /> {t(ai ? 'simpleRun.agent' : 'simpleRun.command')}</strong>
      {!expanded && source === 'stderr' && <code>{source}</code>}
      {data && !error && <span className="simple-muted">
        {view === 'tail' && lines > rows.length ? t('simpleRun.tail', { lines }) : t('simpleRun.total', { lines })}
      </span>}
      <div className="simple-spacer" />
      <CopyOutput text={full} label={t('simpleRun.copyAll', { source })} disabled={!lines || error} />
      <Segmented<LogView> size="small" aria-label={t('simpleRun.logView')} value={view} onChange={onViewChange}
        options={[
          { value: 'hidden', label: <span data-testid="simple-collapse">{t('simpleRun.fold')}</span> },
          { value: 'tail', label: <span data-testid="simple-tail">{t('simpleRun.lastEight')}</span> },
          { value: 'full', label: <span data-testid="simple-expand">{t('simpleRun.unfold')}</span> },
        ]} />
    </div>
    {expanded && <div className="simple-row">
      <Segmented size="small" aria-label={t('simpleRun.logSource')} options={['stdout', 'stderr']} value={source}
        onChange={v => setSource(String(v))} />
      <div className="simple-spacer" />
      {showEditor && <Button type="text" size="small" icon={<ArrowUpOutlined />} onClick={() => toStart.current?.()}>
        {t('simpleRun.first')}</Button>}
    </div>}
    {view !== 'hidden' && <div className={showEditor ? 'simple-log-editor' : 'simple-lines'}>
      {error ? <>
        {t('simpleRun.noLog')} {refresh && <Button size="small" onClick={() => void refresh()}>{t('common.retry')}</Button>}
      </> : !data ? t('common.loading') : !lines
        ? t(data.running ? 'simpleRun.waitLog' : 'simpleRun.emptyLog')
        : expanded ? <><MonacoEditor height="100%" language="plaintext"
          value={data.content} theme={getMonacoThemeName(isDark)} beforeMount={configureMonacoThemes}
          options={READONLY_MONACO_VIEWER_OPTIONS} onMount={(editor, monaco) => {
            toStart.current = () => { editor.setScrollTop(0); editor.focus(); };
            onMount(editor, monaco);
          }} />
          <NodeLogJumpControl key={identity} visible={showJump} scrollbarWidth={scrollbarWidth}
            label={t('runInfo.jumpToLatestLog')} onJump={jumpToLatest} onFocusEditor={focusEditor} /></>
        : rows.map((line, index) => <div key={lines - rows.length + index} data-testid="simple-line">
          <span>{lines - rows.length + index + 1}</span><code>{line}</code>
        </div>)}
    </div>}
  </section>;
}
