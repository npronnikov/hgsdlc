/**
 * TB/LR-переключатель направления графа.
 * Порт 1:1 из frontend/src/components/flow/FlowDirectionToggle.jsx (22 строки).
 */

import { Button, Space } from 'antd';

import type { EdgeDirection } from '../lib/types';

interface FlowDirectionToggleProps {
  direction: EdgeDirection;
  onChange: (direction: EdgeDirection) => void;
}

export function FlowDirectionToggle({ direction, onChange }: FlowDirectionToggleProps): JSX.Element {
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
