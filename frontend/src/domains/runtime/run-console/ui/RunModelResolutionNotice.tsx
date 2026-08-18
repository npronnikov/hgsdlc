import { Alert, Descriptions, Tag, Typography } from 'antd';

const { Text } = Typography;

export interface RunModelResolution {
  version?: number;
  selected_model?: string;
  available_models?: string[];
  defaulted_node_ids?: string[];
  replacements?: Array<{
    node_id: string;
    configured_model: string;
    effective_model: string;
  }>;
  confirmation?: string;
}

export function RunModelResolutionNotice({
  resolution,
  launchSource,
}: {
  resolution?: RunModelResolution | null;
  launchSource?: string | null;
}): JSX.Element | null {
  if (!resolution) return null;
  const replacements = resolution.replacements || [];
  const defaulted = resolution.defaulted_node_ids || [];

  return (
    <div className="run-model-resolution-notice">
      {replacements.length > 0 && (
        <Alert
          type="warning"
          showIcon
          message="AI node models were replaced"
          description={(
            <div>
              {replacements.map((replacement) => (
                <div key={replacement.node_id} className="mono">
                  {replacement.node_id}: {replacement.configured_model} → {replacement.effective_model}
                </div>
              ))}
              <div>
                Confirmation: <Tag color={resolution.confirmation === 'explicit' ? 'blue' : 'orange'}>
                  {resolution.confirmation || 'unknown'}
                </Tag>
                {launchSource ? <Text type="secondary"> source: {launchSource}</Text> : null}
              </div>
            </div>
          )}
        />
      )}
      <Descriptions size="small" column={1} colon={false}>
        <Descriptions.Item label="Selected model">
          <span className="mono">{resolution.selected_model || '—'}</span>
        </Descriptions.Item>
        {defaulted.length > 0 && (
          <Descriptions.Item label="Defaulted nodes">
            <span className="mono">{defaulted.join(', ')}</span>
          </Descriptions.Item>
        )}
      </Descriptions>
    </div>
  );
}
