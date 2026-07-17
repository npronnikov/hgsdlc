import { Space, Tag, Typography } from 'antd';
import { formatTokenCount } from '../../utils/runConsoleFormat.js';

const { Text } = Typography;

function hasPositiveTokenCount(value) {
  const numeric = Number(value);
  return Number.isFinite(numeric) && numeric > 0;
}

function tokenPart(label, value) {
  if (!hasPositiveTokenCount(value)) {
    return null;
  }
  return <span className="mono">{label} {formatTokenCount(value)}</span>;
}

export default function TokenUsageSummary({ tokenUsage, empty = <Text type="secondary">—</Text> }) {
  if (!tokenUsage) {
    return empty;
  }
  return (
    <Space size={6} wrap>
      <span className="mono">in {formatTokenCount(tokenUsage.input_tokens)}</span>
      <span className="mono">out {formatTokenCount(tokenUsage.output_tokens)}</span>
      {tokenPart('cached', tokenUsage.cached_input_tokens)}
      {tokenPart('cache create', tokenUsage.cache_creation_input_tokens)}
      {tokenPart('cache read', tokenUsage.cache_read_input_tokens)}
      {tokenPart('reasoning', tokenUsage.reasoning_output_tokens)}
      <span className="mono">total {formatTokenCount(tokenUsage.total_tokens)}</span>
      {Number(tokenUsage.missing_node_executions || 0) > 0 ? <Tag color="warning">partial</Tag> : null}
    </Space>
  );
}
