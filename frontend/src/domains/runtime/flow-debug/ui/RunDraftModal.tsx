/**
 * RunDraftModal — модалка "Run Draft".
 *
 * Показывает форму запуска debug-run (feature_request / env-переменные, собранные
 * из YAML draft'а). publish_mode и work_branch не вводятся: debug-run всегда идёт
 * publish_mode=branch, ветку debug/<runId> назначает сервер. Сама форма живёт в
 * useFlowDebugger (runDraftForm) — здесь только презентация + обработка ok/cancel.
 */

import type { FormInstance } from 'antd';
import { Card, Form, Input, Modal } from 'antd';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';

export interface RunDraftModalProps {
  open: boolean;
  starting: boolean;
  runDraftForm: FormInstance<{
    feature_request: string;
    env: Record<string, string>;
  }>;
  runDraftRequiredEnvVars: string[];
  onOk: () => void;
  onCancel: () => void;
}

export function RunDraftModal({
  open,
  starting,
  runDraftForm,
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
      okButtonProps={{ 'data-testid': TESTIDS.flowDebug.runDraftConfirm }}
      confirmLoading={starting}
      onOk={onOk}
      onCancel={onCancel}
      destroyOnHidden
    >
      <Form form={runDraftForm} layout="vertical">
        <Form.Item
          label={t('flowDebug.fieldFeatureRequest')}
          name="feature_request"
          rules={[{ required: true, whitespace: true, message: t('flowDebug.ruleDescribeFeatureRequest') }]}
        >
          <Input.TextArea
            rows={6}
            data-testid={TESTIDS.flowDebug.runDraftFeatureRequest}
            placeholder={t('flowDebug.phFeatureRequest')}
          />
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
