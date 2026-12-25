/**
 * ParamsSection — секция параметров запуска на странице RunLaunch.
 * Порт 1:1 из frontend/src/pages/RunLaunch.jsx:734-852 (feature_request, env vars,
 * publish_mode, gate_mode, work_branch)
 * + user_files (приложенные файлы, docs/plans/2026-09-03-run-attachments.md §7).
 *
 * R9 DOM-контракт: классы `run-launch-control-row`, `run-launch-publish-mode-item`,
 * `run-launch-warning-item`, `run-launch-warning-tag` сохранены дословно.
 */

import {
  Button,
  Card,
  Col,
  Form,
  Input,
  Row,
  Select,
  Tag,
  Upload,
  type UploadFile,
  type UploadProps,
} from 'antd';
import {
  CloseOutlined,
  FileExcelOutlined,
  FileTextOutlined,
  PaperClipOutlined,
} from '@ant-design/icons';
import { useEffect } from 'react';
import { useTranslation } from 'react-i18next';
import { displayUserName } from '@domains/runtime/lib';
import { envVariableHint, envVariableLabel } from '@shared/lib/envVariables';
import type { UseRunLaunchResult } from '../hooks';
import { FieldHelp } from './FieldHelp';

interface ParamsSectionProps {
  vm: UseRunLaunchResult;
}

const USER_FILE_EXTENSIONS = ['md', 'txt', 'json', 'xml', 'xsd', 'yaml', 'yml', 'docx', 'doc', 'xlsx', 'xls'];
const USER_FILE_TEXT_EXTENSIONS = ['md', 'txt', 'json', 'xml', 'xsd', 'yaml', 'yml'];
const USER_FILES_MAX_COUNT = 10;
const USER_FILE_MAX_SIZE_BYTES = 5 * 1024 * 1024;
const USER_FILES_MAX_TOTAL_BYTES = 10 * 1024 * 1024;
const USER_FILE_MAX_NAME_CHARS = 200;
const BYTES_PER_MEGABYTE = 1024 * 1024;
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

function formatUserFilesTotal(files: UploadFile[], language: string): string | null {
  if (files.length === 0) {
    return null;
  }
  const totalBytes = files.reduce((sum, file) => sum + (file.size ?? 0), 0);
  const megabytes = totalBytes / BYTES_PER_MEGABYTE;
  const displayMegabytes = megabytes > 0 && megabytes < 0.1 ? 0.1 : megabytes;
  const locale = language.toLowerCase().startsWith('ru') ? 'ru-RU' : 'en-US';
  return new Intl.NumberFormat(locale, {
    minimumFractionDigits: 0,
    maximumFractionDigits: 1,
  }).format(displayMegabytes);
}

function isSpreadsheetFile(name: string): boolean {
  return /\.(?:xls|xlsx)$/i.test(name);
}

interface UserFilesUploadControlProps {
  compact?: boolean;
  fileList?: UploadFile[];
  onChange?: UploadProps['onChange'];
  id?: string;
  'aria-describedby'?: string;
  'aria-invalid'?: boolean | 'true' | 'false';
  'aria-required'?: boolean | 'true' | 'false';
}

export function UserFilesUploadControl({
  compact,
  fileList = [],
  onChange,
  id,
  'aria-describedby': ariaDescribedBy,
  'aria-invalid': ariaInvalid,
  'aria-required': ariaRequired,
}: UserFilesUploadControlProps): JSX.Element {
  const { t, i18n } = useTranslation();
  const { status, errors } = Form.Item.useStatus();
  const total = formatUserFilesTotal(fileList, i18n.resolvedLanguage || i18n.language);
  const summary = total === null
    ? t('runLaunch.userFilesEmptySummary')
    : t('runLaunch.userFilesSummary', { count: fileList.length, size: total });
  const errorId = ariaDescribedBy?.split(/\s+/)[0];
  const uploadInputProps = {
    id,
    'aria-label': t('runLaunch.fieldUserFiles'),
    'aria-describedby': ariaDescribedBy,
    'aria-invalid': ariaInvalid,
    'aria-required': ariaRequired,
  };

  return (
    <div className="run-launch-request-composer-tray">
      <Upload
        {...uploadInputProps}
        multiple
        fileList={fileList}
        accept=".md,.txt,.json,.xml,.xsd,.yaml,.yml,.docx,.doc,.xlsx,.xls"
        // maxCount НЕ ставить: antd молча режет fileList до maxCount — счётчик
        // файлов должен падать в ошибку поля, а не терять файлы
        beforeUpload={() => false}
        onChange={onChange}
        showUploadList={{ showPreviewIcon: false, showDownloadIcon: false }}
        itemRender={(_originNode, file, _files, actions) => (
          <span className="run-launch-request-file" title={file.name}>
            {isSpreadsheetFile(file.name)
              ? <FileExcelOutlined aria-hidden />
              : <FileTextOutlined aria-hidden />}
            <span className="run-launch-request-file-name">{file.name}</span>
            <Button
              type="text"
              size="small"
              icon={<CloseOutlined />}
              aria-label={t('runLaunch.removeUserFile', { name: file.name })}
              onClick={() => actions.remove()}
            />
          </span>
        )}
      >
        <Button
          type="text"
          icon={<PaperClipOutlined />}
          title={t('runLaunch.attachUserFiles')}
          aria-label={t('runLaunch.fieldUserFiles')}
          aria-describedby={ariaDescribedBy}
          aria-invalid={ariaInvalid ?? (status === 'error' || undefined)}
        >
          {!compact && t('runLaunch.attachUserFiles')}
        </Button>
      </Upload>
      {(!compact || fileList.length > 0) && (
        <span className="run-launch-request-composer-summary" aria-live="polite">{summary}</span>
      )}
      {errorId && errors.length > 0 && (
        <span id={errorId} className="run-launch-request-field-error-a11y">
          {errors[0]}
        </span>
      )}
    </div>
  );
}

export function AttachmentField({ compact = false }: { compact?: boolean }) {
  const { t } = useTranslation();
  const form = Form.useFormInstance();
  // Switching layouts remounts this item. Ant preserves its value but drops its validation state.
  useEffect(() => {
    if (form.getFieldValue('user_files')?.length) void form.validateFields(['user_files']).catch(() => {});
  }, [form]);
  return (
    <Form.Item
      className={compact ? 'launch-attachments' : undefined}
      name="user_files"
      noStyle={!compact}
      valuePropName="fileList"
      getValueFromEvent={normalizeUserFilesEvent}
      rules={[userFilesValidator(t)]}
    >
      <UserFilesUploadControl compact={compact} />
    </Form.Item>
  );
}

interface FeatureRequestControlProps {
  value?: string;
  onChange?: React.ChangeEventHandler<HTMLTextAreaElement>;
  id?: string;
  rows?: number;
  autoSize?: { minRows: number; maxRows: number };
  placeholder?: string;
  'aria-describedby'?: string;
  'aria-invalid'?: boolean | 'true' | 'false';
  'aria-required'?: boolean | 'true' | 'false';
}

function FeatureRequestControl(props: FeatureRequestControlProps): JSX.Element {
  const { errors } = Form.Item.useStatus();
  const errorId = props['aria-describedby']?.split(/\s+/)[0];

  return (
    <>
      <Input.TextArea {...props} />
      {errorId && errors.length > 0 && (
        <span id={errorId} className="run-launch-request-field-error-a11y">
          {errors[0]}
        </span>
      )}
    </>
  );
}

/** Композер «задачи»: описание (feature_request) + приложенные файлы. Живёт в
 *  блоке «Задача» (TaskSection); здесь определён, потому что контролы и
 *  валидатор user_files — часть этого же контракта запуска. */
export function FeatureRequestComposer({ compact }: { vm?: UseRunLaunchResult; compact?: boolean }): JSX.Element {
  const { t } = useTranslation();
  const prevUserFiles = (Form.useWatch('prev_user_files', Form.useFormInstance()) as string[] | undefined) || [];
  return (
    <>
      <Form.Item
        label={t('runLaunch.fieldFeatureRequest')}
        htmlFor="run-launch-feature-request"
        required
        className="run-launch-request-composer-item"
      >
        <div className="run-launch-request-composer">
          <Form.Item
            name="feature_request"
            noStyle
            rules={[{ required: true, whitespace: true, message: t('runLaunch.validationDescribeFeature') }]}
          >
            <FeatureRequestControl
              id="run-launch-feature-request"
              rows={compact ? 3 : 6}
              autoSize={compact ? { minRows: 3, maxRows: 8 } : undefined}
              placeholder={t('runLaunch.placeholderDescribeChange')}
            />
          </Form.Item>
          {!compact && <AttachmentField />}
        </div>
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
    </>
  );
}

export function ParamsSection({ vm }: ParamsSectionProps): JSX.Element {
  const { t } = useTranslation();
  const {
    requiredEnvVars,
    publishModeSelectOptions,
    publishModeValue,
  } = vm;
  // Серверное правило CreateRunValidator: publish_mode=pr + 2+ репозиториев +
  // кастомный work_branch → 400 (PR-группа опирается на детерминированные ветки
  // run/<runId>). Блокируем поле и очищаем значение — не даём отправить заведомо
  // невалидную конфигурацию; выбранное приходит из RepoSection через form-поле
  // repository_aliases (vm.selectedRepositoryAliasesValue).
  const selectedRepositoryAliases = Array.isArray(vm.selectedRepositoryAliasesValue)
    ? vm.selectedRepositoryAliasesValue
    : [];
  const workBranchBlocked = publishModeValue === 'pr' && selectedRepositoryAliases.length > 1;

  useEffect(() => {
    if (workBranchBlocked) {
      vm.form.setFieldValue('work_branch', undefined);
    }
  }, [workBranchBlocked, vm.form]);

  return (
    <>
      {requiredEnvVars.length > 0 && (
        <Card size="small" title={t('runLaunch.envVarsTitle')} style={{ marginBottom: 16 }}>
          {requiredEnvVars.map((key) => (
            <Form.Item
              key={key}
              label={envVariableLabel(vm.launchConfig?.flowSnapshot?.env_fields, key)}
              name={['env', key]}
              rules={[{ required: true, whitespace: true, message: t('runLaunch.validationEnterEnvValue', { key }) }]}
            >
              <Input placeholder={envVariableHint(vm.launchConfig?.flowSnapshot?.env_fields, key)} />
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
          <div className="run-launch-work-branch">
            <div className="run-launch-field-heading">
              <label htmlFor="work_branch">{t('runLaunch.fieldWorkBranch')}</label>
              <FieldHelp
                label={t('runLaunch.workBranchHelpLabel')}
                description={t('runLaunch.workBranchHelp')}
              />
            </div>
            <Form.Item
              name="work_branch"
              extra={workBranchBlocked ? t('runLaunch.workBranchBlockedMultiPr') : undefined}
            >
              <Input
                placeholder={t('runLaunch.placeholderWorkBranch')}
                disabled={workBranchBlocked}
              />
            </Form.Item>
          </div>
        </Col>
      </Row>
      {publishModeValue === 'direct_push' && (
        <Form.Item className="run-launch-warning-item">
          <Tag color="warning" className="run-launch-warning-tag">
            {t('runLaunch.warningDirectPush')}
          </Tag>
        </Form.Item>
      )}
    </>
  );
}
