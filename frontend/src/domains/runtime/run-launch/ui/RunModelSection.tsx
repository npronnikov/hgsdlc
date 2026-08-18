import { Alert, Button, Form, Select, Spin, Typography } from 'antd';
import type { UseRunLaunchResult } from '../hooks';

export function RunModelSection({ vm }: { vm: UseRunLaunchResult }): JSX.Element {
  const preflight = vm.modelPreflight;
  if (!vm.selectedProjectId || !vm.selectedFlowCanonical) return <></>;

  if (preflight.loading && !preflight.data) {
    return <Spin size="small" tip="Loading coding agent models…" />;
  }
  if (preflight.error) {
    return (
      <Alert
        type="error"
        showIcon
        message="Coding agent models are unavailable"
        action={<Button size="small" onClick={preflight.retry}>Retry</Button>}
      />
    );
  }
  return (
    <div className="run-launch-model-section">
      <Form.Item
        name="run_model"
        label="Coding agent model"
        rules={[{ required: true, message: 'Select a coding agent model' }]}
        extra="Used for AI nodes without a model and for configured models unavailable to this agent."
      >
        <Select
          loading={preflight.loading}
          options={(preflight.data?.available_models || []).map((model) => ({
            value: model.model_id,
            label: model.name ? `${model.name} (${model.model_id})` : model.model_id,
            title: model.description || undefined,
          }))}
        />
      </Form.Item>
      {(preflight.data?.defaulted_node_ids.length || 0) > 0 && (
        <Typography.Text type="secondary">
          {preflight.data?.defaulted_node_ids.length} AI node(s) without a model will use this selection.
        </Typography.Text>
      )}
      {(preflight.data?.unavailable_model_nodes.length || 0) > 0 && (
        <Alert
          type="warning"
          showIcon
          message={`${preflight.data?.unavailable_model_nodes.length} unavailable node model(s) will be replaced after confirmation.`}
        />
      )}
    </div>
  );
}
