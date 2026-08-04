/**
 * ParamsSection — секция параметров запуска на странице RunLaunch.
 * Порт 1:1 из frontend/src/pages/RunLaunch.jsx:734-852 (feature_request, env vars,
 * publish_mode, gate_mode, work_branch, outbound_hooks, pr_commit_strategy).
 *
 * R9 DOM-контракт: классы `run-launch-control-row`, `run-launch-publish-mode-item`,
 * `run-launch-warning-item`, `run-launch-warning-tag` сохранены дословно.
 */

import { Card, Col, Form, Input, Row, Select, Tag } from 'antd';
import type { UseRunLaunchResult } from '../hooks';

interface ParamsSectionProps {
  vm: UseRunLaunchResult;
}

export function ParamsSection({ vm }: ParamsSectionProps): JSX.Element {
  const {
    requiredEnvVars,
    publishModeSelectOptions,
    publishModeValue,
    prModeEnabled,
    outboundHooks,
  } = vm;

  return (
    <>
      <Form.Item
        label="Feature request"
        name="feature_request"
        className="run-launch-control-item"
        rules={[{ required: true, message: 'Describe feature request' }]}
      >
        <Input.TextArea rows={6} placeholder="Describe the requested change" />
      </Form.Item>
      {requiredEnvVars.length > 0 && (
        <Card size="small" title="Environment variables" style={{ marginBottom: 16 }}>
          {requiredEnvVars.map((key) => (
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
            label="Publish mode"
            name="publish_mode"
            rules={[{ required: true, message: 'Select publish mode' }]}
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
            label="Gate mode"
            name="gate_mode"
            rules={[{ required: true, message: 'Select gate mode' }]}
            initialValue="require_all_gates"
          >
            <Select
              options={[
                { value: 'skip_all_gates', label: 'Skip all gates' },
                { value: 'require_all_gates', label: 'Require all gates' },
                { value: 'require_po_gates_only', label: 'Require PO gates only' },
              ]}
            />
          </Form.Item>
        </Col>
      </Row>
      <Row gutter={12} className="run-launch-control-row run-launch-secondary-fields-row">
        <Col xs={24} md={12}>
          <Form.Item label="Work branch for all selected repos" name="work_branch">
            <Input placeholder="run/&lt;runId&gt; (default)" />
          </Form.Item>
        </Col>
        <Col xs={24} md={12}>
          <Form.Item label="Outbound hooks" name="outbound_hooks">
            <Select
              mode="multiple"
              allowClear
              placeholder="Select hooks for this run"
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
            Warning: If target branch changes before publish, run will fail with PUBLISH_FAILED.
          </Tag>
        </Form.Item>
      )}
      {prModeEnabled && publishModeValue === 'pr' && (
        <Form.Item
          label="PR commit strategy"
          name="pr_commit_strategy"
          initialValue="squash"
          rules={[{ required: true, message: 'Select commit strategy' }]}
        >
          <Select options={[{ value: 'squash', label: 'squash' }]} />
        </Form.Item>
      )}
    </>
  );
}
