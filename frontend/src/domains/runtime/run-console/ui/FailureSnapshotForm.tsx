import { useId, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Flex, Input, Tag, Typography, theme } from 'antd';
import { BranchesOutlined } from '@ant-design/icons';
import { TESTIDS } from '@shared/testids';

interface Props {
  defaultBranch: string;
  repositories: Array<{ alias?: string }>;
  disabled: boolean;
  onChange: (branch?: string) => void;
}

export function FailureSnapshotForm({ defaultBranch, repositories, disabled, onChange }: Props) {
  const { t } = useTranslation();
  const { token } = theme.useToken();
  const id = useId();
  const [value, setValue] = useState('');
  const branch = value.trim() || defaultBranch;

  return (
    <Flex vertical gap="middle" style={{ minWidth: 0 }}>
      <Flex vertical gap={4}>
        <label htmlFor={id}>{t('runConsole.failureSnapshotBranch')}</label>
        <Input id={id} data-testid={TESTIDS.run.snapshotBranch} disabled={disabled} allowClear
          value={value} placeholder={defaultBranch} autoComplete="off" spellCheck={false}
          aria-describedby={id + '-hint'}
          onChange={event => {
            const input = event.target.value;
            setValue(input);
            onChange(input.trim() || undefined);
          }} />
        <Typography.Text id={id + '-hint'} type="secondary">
          {t('runConsole.failureSnapshotBranchHint')}
        </Typography.Text>
      </Flex>
      <Flex vertical gap={6} aria-live="polite" style={{
        padding: token.paddingSM, backgroundColor: token.colorFillQuaternary, borderRadius: token.borderRadiusLG,
      }}>
        <Flex align="center" justify="space-between" wrap gap={4}>
          <Typography.Text strong>{t('runConsole.failureSnapshotDestination')}</Typography.Text>
          {branch === defaultBranch && <Tag color="blue">{t('runConsole.failureSnapshotDefault')}</Tag>}
        </Flex>
        {repositories.map(({ alias }) => (
          <Flex key={alias} align="baseline" gap={6} wrap style={{ overflowWrap: 'anywhere' }}>
            <BranchesOutlined aria-hidden="true" />
            <span>{alias ?? '?'} → {branch}</span>
          </Flex>
        ))}
      </Flex>
    </Flex>
  );
}
