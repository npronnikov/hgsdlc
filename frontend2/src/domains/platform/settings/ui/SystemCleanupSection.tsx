/**
 * SystemCleanupSection — state-less блок System Cleanup (uses useSystemCleanup hook).
 * Дословный порт из pages/Settings.jsx (функция CleanupSection).
 */

import { Button, DatePicker, Descriptions, Space } from 'antd';
import { useSystemCleanup } from '../hooks';
import { SettingRowExpanded, SettingSection } from './SettingSection';

interface SystemCleanupSectionProps {
  readOnly: boolean;
}

export function SystemCleanupSection({ readOnly }: SystemCleanupSectionProps): JSX.Element {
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
      title="Cleanup"
      desc="Preview and permanently delete old runs with their dependent benchmark references and any existing workspace directories."
      last
    >
      <SettingRowExpanded
        label="Delete old runs"
        hint="This operation is destructive. Preview first, then confirm deletion."
        action={
          <Space>
            <Button
              onClick={() => void preview()}
              loading={previewLoading}
              disabled={readOnly || !purgeCutoff || purgeLoading}
            >
              Preview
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
              Delete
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
              <Descriptions.Item label="Runs to delete">
                {purgePreview.candidate_run_count}
              </Descriptions.Item>
              <Descriptions.Item label="Benchmark refs to delete">
                {purgePreview.benchmark_reference_count}
              </Descriptions.Item>
              <Descriptions.Item label="Workspace directories">
                {purgePreview.workspace_directory_count}
              </Descriptions.Item>
            </Descriptions>
          )}
        </Space>
      </SettingRowExpanded>
    </SettingSection>
  );
}
