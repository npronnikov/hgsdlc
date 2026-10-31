import { QuestionCircleOutlined } from '@ant-design/icons';
import { Tooltip } from 'antd';

interface FieldHelpProps {
  label: string;
  description: string;
}

export function FieldHelp({ label, description }: FieldHelpProps): JSX.Element {
  return (
    <Tooltip title={description}>
      <button type="button" className="run-launch-field-help" aria-label={label}>
        <QuestionCircleOutlined />
      </button>
    </Tooltip>
  );
}
