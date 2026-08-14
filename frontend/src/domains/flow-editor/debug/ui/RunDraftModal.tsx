/**
 * RunDraftModal — модалка "Run Draft". Порт строк 1421-1496 v1.
 *
 * Показывает форму запуска debug-run (work_branch / publish_mode / feature_request /
 * env-переменные, собранные из YAML draft'а). Сама форма живёт в useFlowDebugger
 * (runDraftForm) — здесь только презентация + обработка ok/cancel.
 *
 * DOM/className 1:1 с v1.
 */

import type { FormInstance } from 'antd';
import { Alert, Card, Col, Form, Input, Modal, Row, Select, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { PublishModeSelectOption } from '@shared/index';

const { Text } = Typography;
void Text; // Tag-equivalent placeholder; v1 used Text only inside Form labels handled by antd.

export interface RunDraftModalProps {
  open: boolean;
  starting: boolean;
  publishModeSelectOptions: PublishModeSelectOption[];
  runDraftForm: FormInstance<{
    feature_request: string;
    publish_mode: string;
    work_branch: string;
    env: Record<string, string>;
  }>;
  runDraftPublishMode: string | undefined;
  runDraftRequiredEnvVars: string[];
  onOk: () => void;
  onCancel: () => void;
}

export function RunDraftModal({
  open,
  starting,
  publishModeSelectOptions,
  runDraftForm,
  runDraftPublishMode,
  runDraftRequiredEnvVars,
  onOk,
  onCancel,
}: RunDraftModalProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <Modal
      title={t('flowDebug.runDraft')}
      open={open}
      okText={t('flowDebug.runDraft')}
      cancelText={t('common.cancel')}
      confirmLoading={starting}
      onOk={onOk}
      onCancel={onCancel}
      destroyOnHidden
    >
      <Form form={runDraftForm} layout="vertical">
        <Row gutter={12}>
          <Col xs={24} md={12}>
            <Form.Item
              label={t('flowDebug.fieldWorkBranch')}
              name="work_branch"
              tooltip={t('flowDebug.tipWorkBranch')}
            >
              <Input placeholder={t('flowDebug.phWorkBranch')} />
            </Form.Item>
          </Col>
        </Row>
        <Form.Item
          label={t('flowDebug.fieldPublishMode')}
          name="publish_mode"
          rules={[{ required: true, message: t('flowDebug.ruleSelectPublishMode') }]}
        >
          <Select options={publishModeSelectOptions} />
        </Form.Item>
        {(runDraftPublishMode === 'branch' || runDraftPublishMode === 'pr') && (
          <Alert
            type="warning"
            showIcon
            style={{ marginBottom: 16 }}
            message={
              runDraftPublishMode === 'pr'
                ? t('flowDebug.alertPrMode')
                : t('flowDebug.alertBranchMode')
            }
          />
        )}
        <Form.Item
          label={t('flowDebug.fieldFeatureRequest')}
          name="feature_request"
          rules={[{ required: true, message: t('flowDebug.ruleDescribeFeatureRequest') }]}
        >
          <Input.TextArea rows={6} placeholder={t('flowDebug.phFeatureRequest')} />
        </Form.Item>
        {runDraftRequiredEnvVars.length > 0 && (
          <Card size="small" title={t('flowDebug.cardTitleEnvVars')} style={{ marginBottom: 8 }}>
            {runDraftRequiredEnvVars.map((key) => (
              <Form.Item
                key={key}
                label={`env.${key}`}
                name={['env', key]}
                rules={[{ required: true, whitespace: true, message: t('flowDebug.ruleEnvValue', { key }) }]}
              >
                <Input />
              </Form.Item>
            ))}
          </Card>
        )}
      </Form>
    </Modal>
  );
}
