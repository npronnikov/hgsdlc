/**
 * AppLogsSection — живой хвост лога приложения («Журнал сервера» — нижний блок
 * раздела «Воркеры», доступный операторам платформы (ADMIN и FLOW_CONFIGURATOR;
 * бэкенд проверяет requireLogsView).
 * Секция state-less: транспорт и буфер — useAppLogStream (SSE, без preflight),
 * слежение за концом — общий useMonacoLogFollowing.
 */

import { ArrowDownOutlined } from '@ant-design/icons';
import { Alert, Button, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { MonacoEditor as Editor } from '@shared/ui/MonacoEditor';
import { configureMonacoThemes, useMonacoLogFollowing } from '@shared/index';
import { useAppLogStream } from '../hooks';
import type { WorkerSelection } from '../hooks/useWorkerSelection';
import { formatBytes } from '../lib';
import { SettingSection } from './SettingSection';

// Копия READONLY_MONACO_VIEWER_OPTIONS из run-detail/model/runDetailUtils.ts:
// 8-строчный общий viewer-примитив; ради одной константы тянуть витрину чужого
// домена (или её расширять) — дороже дублирования.
const READONLY_MONACO_VIEWER_OPTIONS = {
  readOnly: true,
  minimap: { enabled: false },
  scrollBeyondLastLine: false,
  wordWrap: 'on',
} as const;

interface AppLogsSectionProps {
  monacoTheme: string;
  workerSelection?: WorkerSelection;
}

export function AppLogsSection({ monacoTheme, workerSelection }: AppLogsSectionProps): JSX.Element {
  const { t } = useTranslation();
  const worker = workerSelection?.selectedWorker;
  const canStream = workerSelection == null || (workerSelection.workerDirectoryLoaded
    && (!workerSelection.workerSelectionRequired || worker?.online === true));
  const { content, status, trimmedBytes } = useAppLogStream(worker?.worker_id, canStream, worker?.incarnation_id);
  const offline = status === 'offline' || (worker != null && !worker.online);
  const emptyLogKey = status === 'live' ? 'logsEmpty'
    : status === 'reconnecting' ? 'logsReconnecting' : 'logsConnecting';
  const { onMount, showJump, scrollbarWidth, jumpToLatest } = useMonacoLogFollowing(content);

  return (
    <SettingSection
      title={t('settingsPage.serverJournal')}
      last
      >
        {offline ? (
          <Alert type="warning" showIcon message={t('settingsPage.serverState.workerOffline')} />
        ) : status === 'disabled' ? (
          <Alert
            type="info"
            showIcon
            message={t('settingsPage.logsDisabledTitle')}
            description={t('settingsPage.logsDisabledDesc')}
          />
        ) : !content ? (
          <Typography.Text type="secondary" role="status">{t(`settingsPage.${emptyLogKey}`)}</Typography.Text>
        ) : (
          <>
            <div style={{ position: 'relative' }}>
              <Editor
                height={480}
                language="plaintext"
                key={worker?.incarnation_id}
                value={canStream ? content : ''}
                onMount={onMount}
                beforeMount={configureMonacoThemes}
                theme={monacoTheme}
                options={READONLY_MONACO_VIEWER_OPTIONS}
              />
              {showJump && (
                <Button
                  size="small"
                  icon={<ArrowDownOutlined aria-hidden />}
                  style={{ position: 'absolute', right: scrollbarWidth + 12, bottom: 8 }}
                  onClick={jumpToLatest}
                  data-testid="app-logs-jump"
                >
                  {t('settingsPage.logsJumpToLatest')}
                </Button>
              )}
            </div>
            {trimmedBytes > 0 && (
              <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                {t('settingsPage.logsTrimmedNote', { bytes: formatBytes(trimmedBytes) })}
              </Typography.Text>
            )}
          </>
        )}
      </SettingSection>
  );
}
