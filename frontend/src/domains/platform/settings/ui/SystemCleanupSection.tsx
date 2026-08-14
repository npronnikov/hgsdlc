/**
 * SystemCleanupSection — state-less блок System Cleanup (uses useSystemCleanup hook).
 * Дословный порт из pages/Settings.jsx (функция CleanupSection).
 */

import { Button, DatePicker, Descriptions, Space } from 'antd';
import { useTranslation } from 'react-i18next';
import { useSystemCleanup } from '../hooks';
import { SettingRowExpanded, SettingSection } from './SettingSection';

interface SystemCleanupSectionProps {
  readOnly: boolean;
}

export function SystemCleanupSection({ readOnly }: SystemCleanupSectionProps): JSX.Element {
  const { t } = useTranslation();
  const {
    purgeCutoff,
    setPurgeCutoff,
    purgePreview,
    previewLoading,
    purgeLoading,
    preview,
    apply,
  } = useSystemCleanup();

  return (
    <SettingSection
      title={t('settingsPage.cleanup')}
      desc={t('settingsPage.cleanupDesc')}
      last
    >
      <SettingRowExpanded
        label={t('settingsPage.deleteOldRuns')}
        hint={t('settingsPage.deleteOldRunsHint')}
        action={
          <Space>
            <Button
              onClick={() => void preview()}
              loading={previewLoading}
              disabled={readOnly || !purgeCutoff || purgeLoading}
            >
              {t('settingsPage.preview')}
            </Button>
            <Button
              danger
              type="primary"
              onClick={() => void apply()}
              loading={purgeLoading}
              disabled={
                readOnly ||
                !purgePreview ||
                purgePreview.candidate_run_count === 0 ||
                previewLoading
              }
            >
              {t('common.delete')}
            </Button>
          </Space>
        }
      >
        <Space direction="vertical" size={12} style={{ width: '100%' }}>
          <DatePicker
            showTime
            value={purgeCutoff}
            onChange={setPurgeCutoff}
            disabled={readOnly}
            style={{ width: '100%' }}
          />
          {purgePreview && (
            <Descriptions column={1} bordered size="small">
              <Descriptions.Item label={t('settingsPage.runsToDelete')}>
                {purgePreview.candidate_run_count}
              </Descriptions.Item>
              <Descriptions.Item label={t('settingsPage.benchmarkRefsToDelete')}>
                {purgePreview.benchmark_reference_count}
              </Descriptions.Item>
              <Descriptions.Item label={t('settingsPage.workspaceDirectories')}>
                {purgePreview.workspace_directory_count}
              </Descriptions.Item>
            </Descriptions>
          )}
        </Space>
      </SettingRowExpanded>
    </SettingSection>
  );
}
