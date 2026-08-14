/**
 * BenchmarkRunConfigDialog — модалка конфигурации запуска Benchmark (Run Benchmark button).
 *
 * State-less: всё состояние приходит пропсами из useBenchmarkLab (родитель остаётся
 * единственным владельцем стейта формы).
 *
 * Порт 1:1 из frontend/src/components/benchmark/BenchmarkRunConfigDialog.jsx.
 * DOM/className/data-testid 1:1 с v1.
 */

import { Button, Input, Modal, Select, Space, Typography } from 'antd';
import { PlayCircleOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type {
  LabBenchCase,
  LabProjectRef,
  LabSkillVersion,
} from '../model';
import {
  resolveEffectiveVersionId,
  resolveReadableVersion,
} from '../model';

const { Text } = Typography;

interface BenchmarkRunConfigDialogProps {
  open: boolean;
  onClose: () => void;
  starting: boolean;
  projects: LabProjectRef[];
  projectId: string | null;
  onProjectChange: (value: string | null) => void;
  instruction: string;
  onInstructionChange: (value: string) => void;
  benchCase: LabBenchCase | null;
  versionsA: LabSkillVersion[];
  versionAId: string | null;
  onVersionAChange: (value: string | null) => void;
  versionsB: LabSkillVersion[];
  versionBId: string | null;
  onVersionBChange: (value: string | null) => void;
  onStart: () => Promise<boolean>;
}

function versionOptions(
  versions: LabSkillVersion[],
  t: (key: string, options?: Record<string, unknown>) => string,
): Array<{ value: string; label: string }> {
  return (versions || [])
    .map((v) => ({
      value: v.version_id || '',
      label: `${resolveReadableVersion(v) || t('benchmark.unknownVersion')} (${String(v.status || 'unknown')})`,
    }))
    .filter((option) => option.value);
}

export function BenchmarkRunConfigDialog({
  open,
  onClose,
  starting,
  projects,
  projectId,
  onProjectChange,
  instruction,
  onInstructionChange,
  benchCase,
  versionsA,
  versionAId,
  onVersionAChange,
  versionsB,
  versionBId,
  onVersionBChange,
  onStart,
}: BenchmarkRunConfigDialogProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <Modal
      title={t('benchmark.runBenchmark')}
      open={open}
      onCancel={onClose}
      width={560}
      footer={(
        <Space>
          <Button onClick={onClose}>{t('common.cancel')}</Button>
          <Button
            type="primary"
            icon={<PlayCircleOutlined />}
            loading={starting}
            disabled={starting || !projectId}
            onClick={async () => {
              const started = await onStart();
              if (started) {
                onClose();
              }
            }}
          >
            {t('benchmark.runComparison')}
          </Button>
        </Space>
      )}
    >
      <div className="bench-lab-form">
        <div className="bench-lab-form-row">
          <Text type="secondary" className="bench-lab-form-label">{t('benchmark.fieldProject')}</Text>
          <Select
            placeholder={t('benchmark.placeholderSelectProject')}
            value={projectId || undefined}
            options={projects.map((project) => {
              const repo = project.repositories?.[0];
              const defaultBranch = (repo as { default_branch?: string } | undefined)?.default_branch;
              return {
                value: project.id,
                label: `${project.name || project.id}${defaultBranch ? ` (${defaultBranch})` : ''}`,
              };
            })}
            onChange={onProjectChange}
            className="dialog-input"
          />
        </div>
        <div className="bench-lab-form-row">
          <Text type="secondary" className="bench-lab-form-label">{t('benchmark.fieldInstruction')}</Text>
          <Input.TextArea
            className="bench-lab-instruction"
            value={instruction}
            onChange={(e) => onInstructionChange(e.target.value)}
            autoSize={{ minRows: 4, maxRows: 10 }}
            placeholder={t('benchmark.placeholderTaskForAgent')}
          />
        </div>
        {benchCase?.artifact_type && benchCase?.artifact_id && (
          <div className="bench-lab-form-row">
            <Text type="secondary" className="bench-lab-form-label">
              {t('benchmark.versionA')} <span className="bench-lab-artifact-badge">{benchCase.artifact_id}</span>
            </Text>
            <Select
              value={resolveEffectiveVersionId(versionAId, versionsA) || undefined}
              onChange={(v) => onVersionAChange(v || null)}
              options={versionOptions(versionsA, t)}
              className="dialog-input"
            />
          </div>
        )}
        {benchCase?.artifact_type && benchCase?.artifact_id_b && (
          <div className="bench-lab-form-row">
            <Text type="secondary" className="bench-lab-form-label">
              {t('benchmark.versionB')} <span className="bench-lab-artifact-badge">{benchCase.artifact_id_b}</span>
            </Text>
            <Select
              value={resolveEffectiveVersionId(versionBId, versionsB) || undefined}
              onChange={(v) => onVersionBChange(v || null)}
              options={versionOptions(versionsB, t)}
              className="dialog-input"
            />
          </div>
        )}
      </div>
    </Modal>
  );
}
