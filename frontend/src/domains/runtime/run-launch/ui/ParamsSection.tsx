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

const USER_FILE_EXTENSIONS = ['md', 'txt', 'json', 'xml', 'xsd', 'yaml', 'yml', 'docx', 'doc', 'xlsx', 'xls'];
const USER_FILE_TEXT_EXTENSIONS = ['md', 'txt', 'json', 'xml', 'xsd', 'yaml', 'yml'];
const USER_FILES_MAX_COUNT = 10;
const USER_FILE_MAX_SIZE_BYTES = 5 * 1024 * 1024;
const USER_FILES_MAX_TOTAL_BYTES = 10 * 1024 * 1024;
const USER_FILE_MAX_NAME_CHARS = 200;
// зеркало RunUserFileService.validateFileName: разделители, ':' и Unicode Cc/Cf
// (Cf покрывает biDi-метки U+061C/U+200E/U+200F)
const INVALID_FILE_NAME_RE = /[/\\:]|[\p{Cc}\p{Cf}]/u;
const UTF8_DECODER = new TextDecoder('utf-8', { fatal: true });
const ZIP_MAGIC = [0x50, 0x4b, 0x03, 0x04];
const OLE2_MAGIC = [0xd0, 0xcf, 0x11, 0xe0, 0xa1, 0xb1, 0x1a, 0xe1];

type UserFilesTranslate = (key: string, options?: Record<string, unknown>) => string;

function isValidUserName(name: string): boolean {
  return !!name
    && name.length <= USER_FILE_MAX_NAME_CHARS
    && name !== '.' && name !== '..'
    && !name.startsWith('.')
    && !INVALID_FILE_NAME_RE.test(name);
}

// FileReader вместо Blob.arrayBuffer: jsdom не реализует arrayBuffer/text
function readBytes(file: Blob): Promise<ArrayBuffer> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(reader.result as ArrayBuffer);
    reader.onerror = () => reject(reader.error);
    reader.readAsArrayBuffer(file);
  });
}

/** Правило user_files — зеркалит серверные капы (§1/§4): count/per-file/total,
 *  whitelist расширений, дубликаты по NFC-lowercase stored-имён (a.docx + a.docx.md),
 *  правила имён (validateFileName) и контент: текстовые — строгий UTF-8, docx/xlsx — PK-магия,
 *  doc/xls — OLE2-магия. Листовые артефакты xlsx/xls (<лист>.<имя>.csv) предсказать нельзя —
 *  их коллизии ловит только сервер. */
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
        if (!isValidUserName(name)) {
          throw new Error(t('runLaunch.userFilesBadName', { name }));
        }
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
        // stored-имя как на сервере: docx/doc → <base>.docx.md/.doc.md, прочие — как есть
        const storedName = extension === 'docx' || extension === 'doc'
          ? `${normalized.slice(0, -extension.length - 1)}.${extension}.md`
          : normalized;
        if (seenNames.has(storedName)) {
          throw new Error(t('runLaunch.userFilesDuplicate', { name }));
        }
        seenNames.add(storedName);
        const raw = file.originFileObj;
        if (!raw) {
          continue; // программные значения без Blob — контент остаётся на сервере
        }
        if (USER_FILE_TEXT_EXTENSIONS.includes(extension)) {
          try {
            UTF8_DECODER.decode(await readBytes(raw));
          } catch {
            throw new Error(t('runLaunch.userFilesNotUtf8', { name }));
          }
        } else {
          const magic = extension === 'docx' || extension === 'xlsx' ? ZIP_MAGIC : OLE2_MAGIC;
          const head = new Uint8Array(await readBytes(raw.slice(0, magic.length)));
          if (head.length < magic.length || magic.some((byte, index) => head[index] !== byte)) {
            throw new Error(t('runLaunch.userFilesNotOffice', { name }));
          }
        }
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
        <Upload multiple accept=".md,.txt,.json,.xml,.xsd,.yaml,.yml,.docx,.doc,.xlsx,.xls" beforeUpload={() => false}>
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
