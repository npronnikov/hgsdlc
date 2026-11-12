import { useState } from 'react';
import { ArrowDownOutlined } from '@ant-design/icons';
import { Alert, Button, Tabs } from 'antd';
import { useTranslation } from 'react-i18next';
import { MonacoEditor } from '@shared/ui/MonacoEditor';
import { configureMonacoThemes, getMonacoThemeName } from '@shared/lib/monacoTheme';
import { useMonacoLogFollowing } from '@shared/lib/useMonacoLogFollowing';
import { useThemeMode } from '@shared/theme/ThemeContext';
import { useJudgeAttemptLog } from '../hooks/useBenchmarkCase';

function readableJudgeLog(raw: string): string {
  let output = '';
  for (const line of raw.split('\n').slice(0, -1)) {
    if (!line) continue;
    try {
      const event = JSON.parse(line) as { type?: string; data?: unknown };
      const data = event.data;
      if (event.type === 'agent_message_chunk' || event.type === 'agent_thought_chunk') {
        output += typeof data === 'string' ? data : '';
      } else if (event.type === 'tool_call' && data && typeof data === 'object') {
        const tool = data as { title?: string; kind?: string; status?: string };
        output += '\n[tool] ' + (tool.title || tool.kind || '') + (tool.status ? ' — ' + tool.status : '') + '\n';
      } else if (event.type === 'tool_call_update' && data && typeof data === 'object') {
        const tool = data as { tool_call_id?: string; status?: string };
        output += '\n[tool] ' + (tool.tool_call_id || '') + (tool.status ? ' — ' + tool.status : '') + '\n';
      } else if (event.type === 'done' || event.type === 'error') {
        output += '\n[' + event.type + '] ' + (typeof data === 'string' ? data : '') + '\n';
      }
    } catch { output += line + '\n'; }
  }
  return output.trim();
}

export function BenchmarkJudgeLog({ runId, caseId, evaluationId, running }: {
  runId: string; caseId: string; evaluationId: string; running: boolean;
}): JSX.Element {
  const { t } = useTranslation();
  const { isDark } = useThemeMode();
  const { stdout, stderr, error } = useJudgeAttemptLog(runId, caseId, evaluationId, running);
  const [source, setSource] = useState('stdout');
  const value = (source === 'stdout' ? readableJudgeLog(stdout) : stderr)
    || t(running ? 'benchRebuild.judgeLogWaiting' : 'benchRebuild.judgeLogEmpty');
  const { onMount, showJump, jumpToLatest } = useMonacoLogFollowing(value, {
    identity: evaluationId + '/' + source, followWhile: running,
  });

  return <div className="bm-case-log-viewer">
    {error && <Alert type="error" showIcon message={error} />}
    <Tabs className="bm-case-log-sources" size="small" activeKey={source} onChange={setSource} items={[
      { key: 'stdout', label: t('benchRebuild.judgeOutput') },
      { key: 'stderr', label: t('benchRebuild.judgeErrors') },
    ]} />
    <div className="bm-case-log-editor">
      <MonacoEditor height="100%" language="plaintext" value={value} onMount={onMount}
        beforeMount={configureMonacoThemes} theme={getMonacoThemeName(isDark)}
        options={{ readOnly: true, minimap: { enabled: false }, scrollBeyondLastLine: false,
          wordWrap: 'on', automaticLayout: true, fontSize: 12,
          ariaLabel: t(source === 'stdout' ? 'benchRebuild.judgeOutput' : 'benchRebuild.judgeErrors') }} />
      {showJump && <Button className="bm-case-log-jump" shape="circle" icon={<ArrowDownOutlined aria-hidden />}
        aria-label={t('runInfo.jumpToLatestLog')} title={t('runInfo.jumpToLatestLog')} onClick={jumpToLatest} />}
    </div>
  </div>;
}
