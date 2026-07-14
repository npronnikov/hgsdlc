import { Button, Input, Modal, Select, Space, Typography } from 'antd';
import { PlayCircleOutlined } from '@ant-design/icons';
import { resolveReadableVersion, resolveEffectiveVersionId } from '../../utils/benchmarkLabFormat.js';

const { Text } = Typography;

// Презентационный диалог запуска бенчмарка (вынесен из BenchmarkLab, H2).
// Своего состояния не держит — всё приходит пропсами, родитель остаётся
// единственным владельцем стейта формы.
function versionOptions(versions) {
  return (versions || []).map((v) => ({
    value: v.version_id || '',
    label: `${resolveReadableVersion(v) || 'Unknown version'} (${String(v.status || 'unknown')})`,
  })).filter((option) => option.value);
}

export default function BenchmarkRunConfigDialog({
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
}) {
  return (
    <Modal
      title="Run Benchmark"
      open={open}
      onCancel={onClose}
      width={560}
      footer={(
        <Space>
          <Button onClick={onClose}>Cancel</Button>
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
            Run Comparison
          </Button>
        </Space>
      )}
    >
      <div className="bench-lab-form">
        <div className="bench-lab-form-row">
          <Text type="secondary" className="bench-lab-form-label">Project</Text>
          <Select
            placeholder="Select project"
            value={projectId || undefined}
            options={projects.map((project) => ({
              value: project.id,
              label: `${project.name}${project.repositories?.[0]?.default_branch ? ` (${project.repositories[0].default_branch})` : ''}`,
            }))}
            onChange={onProjectChange}
            className="dialog-input"
          />
        </div>
        <div className="bench-lab-form-row">
          <Text type="secondary" className="bench-lab-form-label">Instruction</Text>
          <Input.TextArea
            className="bench-lab-instruction"
            value={instruction}
            onChange={(e) => onInstructionChange(e.target.value)}
            autoSize={{ minRows: 4, maxRows: 10 }}
            placeholder="Task for the coding agent…"
          />
        </div>
        {benchCase?.artifact_type && benchCase?.artifact_id && (
          <div className="bench-lab-form-row">
            <Text type="secondary" className="bench-lab-form-label">
              Version A
              {' '}
              <span className="bench-lab-artifact-badge">{benchCase.artifact_id}</span>
            </Text>
            <Select
              value={resolveEffectiveVersionId(versionAId, versionsA) || undefined}
              onChange={(v) => onVersionAChange(v || null)}
              options={versionOptions(versionsA)}
              className="dialog-input"
            />
          </div>
        )}
        {benchCase?.artifact_type && benchCase?.artifact_id_b && (
          <div className="bench-lab-form-row">
            <Text type="secondary" className="bench-lab-form-label">
              Version B
              {' '}
              <span className="bench-lab-artifact-badge">{benchCase.artifact_id_b}</span>
            </Text>
            <Select
              value={resolveEffectiveVersionId(versionBId, versionsB) || undefined}
              onChange={(v) => onVersionBChange(v || null)}
              options={versionOptions(versionsB)}
              className="dialog-input"
            />
          </div>
        )}
      </div>
    </Modal>
  );
}
