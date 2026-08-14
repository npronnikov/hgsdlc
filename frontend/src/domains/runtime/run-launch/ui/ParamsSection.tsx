/**
 * ParamsSection — секция параметров запуска на странице RunLaunch.
 * Порт 1:1 из frontend/src/pages/RunLaunch.jsx:734-852 (feature_request, env vars,
 * publish_mode, gate_mode, work_branch, outbound_hooks, pr_commit_strategy).
 *
 * R9 DOM-контракт: классы `run-launch-control-row`, `run-launch-publish-mode-item`,
 * `run-launch-warning-item`, `run-launch-warning-tag` сохранены дословно.
 */

import { Card, Col, Form, Input, Row, Select, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UseRunLaunchResult } from '../hooks';

interface ParamsSectionProps {
  vm: UseRunLaunchResult;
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
