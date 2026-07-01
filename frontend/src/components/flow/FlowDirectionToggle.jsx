import { Button, Space } from 'antd';

export function FlowDirectionToggle({ direction, onChange }) {
  return (
    <Space>
      <Button
        size="small"
        type={direction === 'LR' ? 'primary' : 'default'}
        onClick={() => onChange('LR')}
      >
        LR
      </Button>
      <Button
        size="small"
        type={direction === 'TB' ? 'primary' : 'default'}
        onClick={() => onChange('TB')}
      >
        TB
      </Button>
    </Space>
  );
}
