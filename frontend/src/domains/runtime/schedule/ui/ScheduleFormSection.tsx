/**
 * ScheduleFormSection — модальная форма создания/редактирования расписания.
 * Порт 1:1 из frontend/src/pages/Schedule.jsx:824-1100 (Modal + Form).
 *
 * R9 DOM-контракт: классы `schedule-form-grid`, `schedule-project-item`,
 * `schedule-repositories-overrides`, `schedule-repositories-row`, `schedule-flow-select-row`,
 * `run-launch-branch-overrides-trigger`, `run-launch-branch-overrides-fields`,
 * `run-launch-repository-branch-override`, `run-launch-alias-mapping-fields`,
 * `run-launch-alias-mapping-row`, `run-launch-alias-mapping-cell`,
 * `run-launch-repository-label` сохранены дословно (Schedule разделяет DOM-словарь
 * с RunLaunch — это намеренно в v1, оставляем как есть).
 */

import { Button, Card, Form, Input, Modal, Select } from 'antd';
import type { UseScheduleResult } from '../hooks';
import {
  OVERLAP_LABELS,
  SCHEDULE_DEFAULT_TIMEZONE,
} from '../hooks';

interface ScheduleFormSectionProps {
  vm: UseScheduleResult;
}

export function ScheduleFormSection({ vm }: ScheduleFormSectionProps): JSX.Element {
  const {
    form,
    createOpen,
    editingSchedule,
    closeDialog,
    submitSchedule,
    submitting,
    projects,
    setSelectedProjectId,
    setSelectedFlowId,
    flowOptions,
    selectedProjectRepositoryOptions,
    selectedProjectRepositories,
    selectedScheduleRepositories,
    selectedProjectIsMultirepository,
    selectedFlowIsMultirepository,
    selectedProjectAliasOptionsForArtifacts,
    selectedProjectAliasOptionsForMapping,
    flowAliasOptionsForMapping,
    flowAliasByProjectAlias,
    branchOverridesOpen,
    setBranchOverridesOpen,
    repositoryMappingOpen,
    setRepositoryMappingOpen,
    handleRepositoryAliasesChange,
    handleFlowAliasMappingChange,
    publishModeSelectOptions,
    publishModeValue,
    requiredEnvVars,
    flowDetailsLoading,
  } = vm;

  return (
    <Modal
      title={editingSchedule ? 'Edit schedule' : 'Create schedule'}
      open={createOpen}
      onCancel={closeDialog}
      onOk={() => void submitSchedule()}
      confirmLoading={submitting}
      width={760}
      okText={editingSchedule ? 'Save' : 'Create'}
    >
      <Form form={form} layout="vertical">
        <div className="schedule-form-grid">
          <Form.Item
            name="project_id"
            label="Project"
            className="schedule-project-item"
            rules={[{ required: true, message: 'Select project' }]}
          >
            <Select
              options={projects.map((project) => ({
                value: project.id,
                label: project.name || project.id,
              }))}
              onChange={(value) => setSelectedProjectId(value)}
            />
          </Form.Item>

          <div className="schedule-repositories-overrides">
            <div className="schedule-repositories-row">
              {selectedProjectRepositoryOptions.length > 0 &&
                (selectedProjectRepositories.length > 1 ? (
                  <Form.Item
                    name="repository_aliases"
                    label="Repositories to be used for this schedule"
                    rules={[{ required: true, message: 'Select repositories' }]}
                  >
                    <Select
                      mode="multiple"
                      options={selectedProjectRepositoryOptions}
                      optionLabelProp="tagLabel"
                      placeholder="Select repository aliases"
                      onChange={(value) => handleRepositoryAliasesChange(value as string[])}
                    />
                  </Form.Item>
                ) : (
                  <Form.Item
                    name="repository_aliases"
                    label="Repositories to be used for this schedule"
                    rules={[{ required: true, message: 'Select repository' }]}
                    getValueProps={(value) => ({
                      value: Array.isArray(value) ? value[0] : undefined,
                    })}
                    getValueFromEvent={(value) => (value ? [value] : [])}
                  >
                    <Select
                      options={selectedProjectRepositoryOptions}
                      optionLabelProp="tagLabel"
                      placeholder="Select repository alias"
                      onChange={(value) => handleRepositoryAliasesChange(value as string)}
                    />
                  </Form.Item>
                ))}
              {selectedScheduleRepositories.length > 0 && (
                <Button
                  type="text"
                  className="run-launch-branch-overrides-trigger"
                  aria-expanded={branchOverridesOpen}
                  onClick={() => setBranchOverridesOpen((value) => !value)}
                >
                  Branch overrides
                </Button>
              )}
            </div>

            {selectedScheduleRepositories.length > 0 && branchOverridesOpen && (
              <div className="run-launch-branch-overrides-fields">
                {selectedScheduleRepositories.map((repository) => (
                  <Form.Item
                    key={repository.alias}
                    label={`Checkout branch override for repo '${repository.alias}'`}
                    name={['repository_branch_overrides', repository.alias]}
                    className="run-launch-repository-branch-override"
                  >
                    <Input placeholder={repository.default_branch || 'main'} />
                  </Form.Item>
                ))}
              </div>
            )}
          </div>

          {!vm.showProjectArtifactsRepositorySelect && !selectedFlowIsMultirepository && (
            <Form.Item name="flow_repository_alias" hidden>
              <Input />
            </Form.Item>
          )}

          <Form.Item name="target_branch" hidden>
            <Input />
          </Form.Item>

          <div className="schedule-flow-select-row">
            <Form.Item
              name="flow_id"
              label="Flow"
              rules={[{ required: true, message: 'Select flow' }]}
            >
              <Select
                options={flowOptions}
                showSearch
                optionFilterProp="label"
                filterOption={(input, option) => {
                  const query = input.toLowerCase();
                  const searchableText = `${option?.canonicalName || ''} ${option?.label || ''}`;
                  return searchableText.toLowerCase().includes(query);
                }}
                onChange={(value) => setSelectedFlowId(value)}
              />
            </Form.Item>

            {vm.showProjectArtifactsRepositorySelect && (
              <Form.Item
                name="flow_repository_alias"
                label="Repository to store project scoped artifacts"
                rules={[{ required: true, message: 'Select repository for project artifacts' }]}
              >
                <Select
                  options={selectedProjectAliasOptionsForArtifacts}
                  placeholder="Select repository alias"
                />
              </Form.Item>
            )}

            {selectedProjectIsMultirepository &&
              vm.selectedFlowId &&
              selectedFlowIsMultirepository && (
                <Button
                  type="text"
                  className="run-launch-branch-overrides-trigger"
                  aria-expanded={repositoryMappingOpen}
                  onClick={() => setRepositoryMappingOpen((value) => !value)}
                >
                  Map aliases
                </Button>
              )}
          </div>

          {repositoryMappingOpen && selectedProjectAliasOptionsForMapping.length > 0 && (
            <div className="run-launch-alias-mapping-fields">
              {selectedProjectAliasOptionsForMapping.map((projectAliasOption) => (
                <div key={projectAliasOption.value} className="run-launch-alias-mapping-row">
                  <div className="run-launch-alias-mapping-cell">
                    <span className="run-launch-repository-label">project alias</span>
                    <Select
                      value={projectAliasOption.value}
                      options={selectedProjectAliasOptionsForMapping}
                      disabled
                    />
                  </div>
                  <div className="run-launch-alias-mapping-cell">
                    <span className="run-launch-repository-label">flow alias</span>
                    <Select
                      allowClear
                      value={flowAliasByProjectAlias[projectAliasOption.value] || undefined}
                      options={flowAliasOptionsForMapping}
                      placeholder="—"
                      onChange={(value) =>
                        handleFlowAliasMappingChange(projectAliasOption.value, value)
                      }
                    />
                  </div>
                </div>
              ))}
            </div>
          )}

          <Form.Item
            name="publish_mode"
            label="Publish mode"
            rules={[{ required: true, message: 'Select publish mode' }]}
          >
            <Select options={publishModeSelectOptions} />
          </Form.Item>

          <Form.Item
            name="gate_mode"
            label="Gate mode"
            initialValue="require_all_gates"
            rules={[{ required: true, message: 'Select gate mode' }]}
          >
            <Select
              options={[
                { value: 'skip_all_gates', label: 'Skip all gates' },
                { value: 'require_all_gates', label: 'Require all gates' },
                { value: 'require_po_gates_only', label: 'Require PO gates only' },
              ]}
            />
          </Form.Item>

          <Form.Item name="ai_session_mode" hidden initialValue="isolated_attempt_sessions">
            <Input />
          </Form.Item>

          <Form.Item name="work_branch" label="Work branch">
            <Input placeholder="run/<runId> default" />
          </Form.Item>

          {publishModeValue === 'pr' && (
            <Form.Item name="pr_commit_strategy" label="PR commit strategy" initialValue="squash">
              <Select options={[{ value: 'squash', label: 'squash' }]} />
            </Form.Item>
          )}

          <Form.Item
            name="cron_expr"
            label="Cron expression"
            rules={[{ required: true, message: 'Specify cron expression' }]}
          >
            <Input placeholder="0 */30 * * * *" />
          </Form.Item>

          <Form.Item
            name="timezone"
            label="Timezone"
            rules={[{ required: true, message: 'Specify timezone' }]}
            initialValue={SCHEDULE_DEFAULT_TIMEZONE}
          >
            <Input />
          </Form.Item>

          <Form.Item
            name="overlap_strategy"
            label="Overlap strategy"
            initialValue="skip"
            rules={[{ required: true, message: 'Select overlap strategy' }]}
          >
            <Select
              options={[
                { value: 'skip', label: OVERLAP_LABELS.skip },
                { value: 'queue_one', label: OVERLAP_LABELS.queue_one },
                { value: 'start_anyway', label: OVERLAP_LABELS.start_anyway },
              ]}
            />
          </Form.Item>
        </div>

        <Form.Item
          name="feature_request"
          label="Feature request"
          rules={[{ required: true, message: 'Describe feature request' }]}
        >
          <Input.TextArea rows={5} />
        </Form.Item>

        {requiredEnvVars.length > 0 && (
          <Card size="small" title="Environment" loading={flowDetailsLoading} style={{ marginTop: 8 }}>
            {requiredEnvVars.map((key) => (
              <Form.Item
                key={key}
                label={`env.${key}`}
                name={['env', key]}
                rules={[
                  { required: true, whitespace: true, message: `Enter value for env.${key}` },
                ]}
              >
                <Input />
              </Form.Item>
            ))}
          </Card>
        )}
      </Form>
    </Modal>
  );
}
