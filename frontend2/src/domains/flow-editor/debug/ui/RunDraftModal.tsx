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
  return (
    <Modal
      title="Run Draft"
      open={open}
      okText="Run Draft"
      cancelText="Cancel"
      confirmLoading={starting}
      onOk={onOk}
      onCancel={onCancel}
      destroyOnHidden
    >
      <Form form={runDraftForm} layout="vertical">
        <Row gutter={12}>
          <Col xs={24} md={12}>
            <Form.Item
              label="Work branch (commits land here)"
              name="work_branch"
              tooltip="Optional. The new branch the run's commits go to. Pushed in publish_mode=branch and used as the PR head in publish_mode=pr."
            >
              <Input placeholder="debug/<timestamp> (default)" />
            </Form.Item>
          </Col>
        </Row>
        <Form.Item
          label="Publish mode"
          name="publish_mode"
          rules={[{ required: true, message: 'Select publish mode' }]}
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
                ? 'This mode will push branch changes and create a pull request.'
                : 'This mode will push branch changes to the remote repository.'
            }
          />
        )}
        <Form.Item
          label="Feature request"
          name="feature_request"
          rules={[{ required: true, message: 'Describe feature request' }]}
        >
          <Input.TextArea rows={6} placeholder="Describe the requested change" />
        </Form.Item>
        {runDraftRequiredEnvVars.length > 0 && (
          <Card size="small" title="Environment variables" style={{ marginBottom: 8 }}>
            {runDraftRequiredEnvVars.map((key) => (
              <Form.Item
                key={key}
                label={`env.${key}`}
                name={['env', key]}
                rules={[{ required: true, whitespace: true, message: `Enter value for env.${key}` }]}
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
