/**
 * ParamsSection — секция параметров запуска на странице RunLaunch.
 * Порт 1:1 из frontend/src/pages/RunLaunch.jsx:734-852 (feature_request, env vars,
 * publish_mode, gate_mode, work_branch, outbound_hooks, pr_commit_strategy)
 * + user_files (приложенные файлы, docs/plans/2026-09-03-run-attachments.md §7).
 *
 * R9 DOM-контракт: классы `run-launch-control-row`, `run-launch-publish-mode-item`,
 * `run-launch-warning-item`, `run-launch-warning-tag` сохранены дословно.
 */

import { Button, Card, Col, Form, Input, Row, Select, Tag, Upload, type UploadFile } from 'antd';
import { PaperClipOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { displayUserName } from '@domains/runtime/lib';
import type { UseRunLaunchResult } from '../hooks';

interface ParamsSectionProps {
  vm: UseRunLaunchResult;
}

const USER_FILE_EXTENSIONS = ['md', 'txt', 'docx', 'xlsx'];
const USER_FILES_MAX_COUNT = 10;
const USER_FILE_MAX_SIZE_BYTES = 5 * 1024 * 1024;
const USER_FILES_MAX_TOTAL_BYTES = 10 * 1024 * 1024;

type UserFilesTranslate = (key: string, options?: Record<string, unknown>) => string;

/** Правило user_files — зеркалит серверные капы (§1/§4): count/per-file/total,
 *  whitelist расширений, дубликаты по NFC-lowercase stored-имён (§1: a.docx + a.docx.txt). */
export function userFilesValidator(t: UserFilesTranslate): {
  validator: (rule: unknown, value: UploadFile[] | null | undefined) => Promise<void>;
} {
  return {
    validator: async (_rule, value) => {
      const files = value || [];
      if (files.length > USER_FILES_MAX_COUNT) {
        throw new Error(t('runLaunch.userFilesTooMany'));
      }
      const seenNames = new Set<string>();
      let totalSize = 0;
      for (const file of files) {
        const name = file.name || '';
        const dotIndex = name.lastIndexOf('.');
        const extension = dotIndex >= 0 ? name.slice(dotIndex + 1).toLowerCase() : '';
        if (!USER_FILE_EXTENSIONS.includes(extension)) {
          throw new Error(t('runLaunch.userFilesBadType', { name }));
        }
        const size = file.size ?? 0;
        if (size > USER_FILE_MAX_SIZE_BYTES) {
          throw new Error(t('runLaunch.userFilesTooLarge', { name }));
        }
        totalSize += size;
        const normalized = name.normalize('NFC').toLowerCase();
        // stored-имя как на сервере (RunUserFileService.storedNameOf): docx→.docx.txt, xlsx→.xlsx.csv
        const storedName = extension === 'docx'
          ? `${normalized.slice(0, -'.docx'.length)}.docx.txt`
          : extension === 'xlsx'
            ? `${normalized.slice(0, -'.xlsx'.length)}.xlsx.csv`
            : normalized;
        if (seenNames.has(storedName)) {
          throw new Error(t('runLaunch.userFilesDuplicate', { name }));
        }
        seenNames.add(storedName);
      }
      if (totalSize > USER_FILES_MAX_TOTAL_BYTES) {
        throw new Error(t('runLaunch.userFilesTotalTooLarge'));
      }
    },
  };
}

function normalizeUserFilesEvent(event: { fileList?: UploadFile[] } | UploadFile[]): UploadFile[] {
  return Array.isArray(event) ? event : event?.fileList || [];
}

export function ParamsSection({ vm }: ParamsSectionProps): JSX.Element {
  const { t } = useTranslation();
  const {
    requiredEnvVars,
    publishModeSelectOptions,
    publishModeValue,
    prModeEnabled,
    outboundHooks,
  } = vm;
  const prevUserFiles = (Form.useWatch('prev_user_files', vm.form) as string[] | undefined) || [];

  return (
    <>
      <Form.Item
        label={t('runLaunch.fieldFeatureRequest')}
        name="feature_request"
        className="run-launch-control-item"
        rules={[{ required: true, message: t('runLaunch.validationDescribeFeature') }]}
      >
        <Input.TextArea rows={6} placeholder={t('runLaunch.placeholderDescribeChange')} />
      </Form.Item>
      <Form.Item
        label={t('runLaunch.fieldUserFiles')}
        name="user_files"
        className="run-launch-control-item"
        // maxCount НЕ ставить: antd молча режет fileList до maxCount — счётчик
        // файлов должен падать в ошибку поля, а не терять файлы
        valuePropName="fileList"
        getValueFromEvent={normalizeUserFilesEvent}
        rules={[userFilesValidator(t)]}
        extra={t('runLaunch.userFilesHint')}
      >
        <Upload multiple accept=".md,.txt,.docx,.xlsx" beforeUpload={() => false}>
          <Button icon={<PaperClipOutlined />} aria-label={t('runLaunch.fieldUserFiles')} />
        </Upload>
      </Form.Item>
      <Form.Item name="prev_user_files" hidden>
        <Input />
      </Form.Item>
      {prevUserFiles.length > 0 && (
        <Form.Item className="run-launch-control-item">
          <Tag>
            {t('runLaunch.userFilesPrevAttached', {
              names: prevUserFiles.map(displayUserName).join(', '),
            })}
          </Tag>
        </Form.Item>
      )}
      {requiredEnvVars.length > 0 && (
        <Card size="small" title={t('runLaunch.envVarsTitle')} style={{ marginBottom: 16 }}>
          {requiredEnvVars.map((key) => (
            <Form.Item
              key={key}
              label={`env.${key}`}
              name={['env', key]}
              rules={[{ required: true, whitespace: true, message: t('runLaunch.validationEnterEnvValue', { key }) }]}
            >
              <Input />
            </Form.Item>
          ))}
        </Card>
      )}
      <Form.Item name="ai_session_mode" hidden initialValue="isolated_attempt_sessions">
        <Input />
      </Form.Item>
      {!vm.showProjectArtifactsRepositorySelect && (
        <Form.Item name="flow_repository_alias" hidden>
          <Input />
        </Form.Item>
      )}
      <Row gutter={12} className="run-launch-control-row">
        <Col xs={24} md={12}>
          <Form.Item
            className="run-launch-publish-mode-item"
            label={t('runLaunch.fieldPublishMode')}
            name="publish_mode"
            rules={[{ required: true, message: t('runLaunch.validationSelectPublishMode') }]}
          >
            <Select
              options={publishModeSelectOptions}
              onChange={(value) => {
                if (value === 'pr' && !vm.form.getFieldValue('pr_commit_strategy')) {
                  vm.form.setFieldValue('pr_commit_strategy', 'squash');
                }
              }}
            />
          </Form.Item>
        </Col>
        <Col xs={24} md={12}>
          <Form.Item
            label={t('runLaunch.fieldGateMode')}
            name="gate_mode"
            rules={[{ required: true, message: t('runLaunch.validationSelectGateMode') }]}
            initialValue="require_all_gates"
          >
            <Select
              options={[
                { value: 'skip_all_gates', label: t('runLaunch.gateModeSkipAll') },
                { value: 'require_all_gates', label: t('runLaunch.gateModeRequireAll') },
                { value: 'require_po_gates_only', label: t('runLaunch.gateModeRequirePoOnly') },
              ]}
            />
          </Form.Item>
        </Col>
      </Row>
      <Row gutter={12} className="run-launch-control-row run-launch-secondary-fields-row">
        <Col xs={24} md={12}>
          <Form.Item label={t('runLaunch.fieldWorkBranch')} name="work_branch">
            <Input placeholder={t('runLaunch.placeholderWorkBranch')} />
          </Form.Item>
        </Col>
        <Col xs={24} md={12}>
          <Form.Item label={t('runLaunch.fieldOutboundHooks')} name="outbound_hooks">
            <Select
              mode="multiple"
              allowClear
              placeholder={t('runLaunch.placeholderSelectHooks')}
              options={outboundHooks.map((hook) => ({
                value: hook.id,
                label: `${hook.name} · ${hook.event}`,
              }))}
            />
          </Form.Item>
        </Col>
      </Row>
      {publishModeValue === 'direct_push' && (
        <Form.Item className="run-launch-warning-item">
          <Tag color="warning" className="run-launch-warning-tag">
            {t('runLaunch.warningDirectPush')}
          </Tag>
        </Form.Item>
      )}
      {prModeEnabled && publishModeValue === 'pr' && (
        <Form.Item
          label={t('runLaunch.fieldPrCommitStrategy')}
          name="pr_commit_strategy"
          initialValue="squash"
          rules={[{ required: true, message: t('runLaunch.validationSelectCommitStrategy') }]}
        >
          <Select options={[{ value: 'squash', label: 'squash' }]} />
        </Form.Item>
      )}
    </>
  );
}
