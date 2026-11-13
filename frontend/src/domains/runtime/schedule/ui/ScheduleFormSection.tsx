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

import { useEffect } from 'react';
import { Alert, Button, Card, Form, Input, Modal, Select } from 'antd';
import { useTranslation } from 'react-i18next';
import { OptionalEnvironmentFields } from '@shared/ui/OptionalEnvironmentFields';
import { envVariableHint, envVariableLabel } from '@shared/lib/envVariables';
import type { UseScheduleResult } from '../hooks';
import { ScheduleExternalGateBindings } from './ScheduleExternalGateBindings';
import {
  gateModeLabels,
  overlapLabels,
  SCHEDULE_DEFAULT_TIMEZONE,
} from '../hooks';

interface ScheduleFormSectionProps {
  vm: UseScheduleResult;
}

export function ScheduleFormSection({ vm }: ScheduleFormSectionProps): JSX.Element {
  const { t } = useTranslation();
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

  const overlapLabelMap = overlapLabels(t);
  const overlapStrategy = Form.useWatch('overlap_strategy', form);
  const gateModeLabelMap = gateModeLabels(t);

  // Серверное правило CreateRunValidator (валидация командой едина для прямых
  // запусков и расписаний): publish_mode=pr + 2+ репозиториев + кастомный
  // work_branch → 400. Блокируем поле и очищаем значение — не даём сохранить
  // заведомо невалидную конфигурацию.
  const workBranchBlocked = publishModeValue === 'pr' && selectedScheduleRepositories.length > 1;

  useEffect(() => {
    if (workBranchBlocked) {
      form.setFieldValue('work_branch', undefined);
    }
  }, [workBranchBlocked, form]);

  return (
    <Modal
      title={editingSchedule ? t('schedule.editTitle') : t('schedule.createTitle')}
      open={createOpen}
      onCancel={closeDialog}
      onOk={() => void submitSchedule()}
      confirmLoading={submitting}
      okButtonProps={{ disabled: !vm.canSubmitSchedule }}
      width={760}
      okText={editingSchedule ? t('common.save') : t('common.create')}
    >
      <Form form={form} layout="vertical">
        {vm.flowDetailsError && <Alert type="error" showIcon
          message={t('schedule.requiredDataUnavailable')} description={vm.flowDetailsError}
          action={<Button onClick={vm.retryFlowDetails}>{t('common.retry')}</Button>} />}
        {!vm.dataReady && !vm.loading && <Alert type="error" showIcon
          message={t('schedule.requiredDataUnavailable')}
          action={<Button onClick={() => void vm.loadData()}>{t('common.retry')}</Button>} />}
        <div className="schedule-form-grid">
          <Form.Item
            name="project_id"
            label={t('schedule.fieldProject')}
            className="schedule-project-item"
            rules={[{ required: true, message: t('schedule.validationSelectProject') }]}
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
                    label={t('schedule.fieldRepositoriesForSchedule')}
                    rules={[{ required: true, message: t('schedule.validationSelectRepositories') }]}
                  >
                    <Select
                      mode="multiple"
                      options={selectedProjectRepositoryOptions}
                      optionLabelProp="tagLabel"
                      placeholder={t('schedule.placeholderSelectRepositoryAliases')}
                      onChange={(value) => handleRepositoryAliasesChange(value as string[])}
                    />
                  </Form.Item>
                ) : (
                  <Form.Item
                    name="repository_aliases"
                    label={t('schedule.fieldRepositoriesForSchedule')}
                    rules={[{ required: true, message: t('schedule.validationSelectRepository') }]}
                    getValueProps={(value) => ({
                      value: Array.isArray(value) ? value[0] : undefined,
                    })}
                    getValueFromEvent={(value) => (value ? [value] : [])}
                  >
                    <Select
                      options={selectedProjectRepositoryOptions}
                      optionLabelProp="tagLabel"
                      placeholder={t('schedule.placeholderSelectRepositoryAlias')}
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
                  {t('schedule.branchOverrides')}
                </Button>
              )}
            </div>

            {selectedScheduleRepositories.length > 0 && branchOverridesOpen && (
              <div className="run-launch-branch-overrides-fields">
                {selectedScheduleRepositories.map((repository) => (
                  <Form.Item
                    key={repository.alias}
                    label={t('schedule.checkoutBranchOverride', { alias: repository.alias })}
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
              label={t('schedule.fieldFlow')}
              rules={[{ required: true, message: t('schedule.validationSelectFlow') }]}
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
                label={t('schedule.fieldArtifactsRepository')}
                rules={[{ required: true, message: t('schedule.validationSelectArtifactsRepository') }]}
              >
                <Select
                  options={selectedProjectAliasOptionsForArtifacts}
                  placeholder={t('schedule.placeholderSelectRepositoryAlias')}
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
                  {t('schedule.mapAliases')}
                </Button>
              )}
          </div>

          {repositoryMappingOpen && selectedProjectAliasOptionsForMapping.length > 0 && (
            <div className="run-launch-alias-mapping-fields">
              {selectedProjectAliasOptionsForMapping.map((projectAliasOption) => (
                <div key={projectAliasOption.value} className="run-launch-alias-mapping-row">
                  <div className="run-launch-alias-mapping-cell">
                    <span className="run-launch-repository-label">{t('schedule.projectAlias')}</span>
                    <Select
                      value={projectAliasOption.value}
                      options={selectedProjectAliasOptionsForMapping}
                      disabled
                    />
                  </div>
                  <div className="run-launch-alias-mapping-cell">
                    <span className="run-launch-repository-label">{t('schedule.flowAlias')}</span>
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

          <ScheduleExternalGateBindings state={vm.gatePreflight} open={createOpen}
            editingSchedule={editingSchedule} />

          <Form.Item
            name="publish_mode"
            label={t('schedule.fieldPublishMode')}
            rules={[{ required: true, message: t('schedule.validationSelectPublishMode') }]}
          >
            <Select options={publishModeSelectOptions} />
          </Form.Item>

          <Form.Item
            name="gate_mode"
            label={t('runLaunch.fieldGateMode')}
            initialValue="require_all_gates"
            rules={[{ required: true, message: t('schedule.validationSelectGateMode') }]}
          >
            <Select
              options={[
                { value: 'skip_all_gates', label: gateModeLabelMap.skip_all_gates },
                { value: 'require_all_gates', label: gateModeLabelMap.require_all_gates },
                { value: 'require_po_gates_only', label: gateModeLabelMap.require_po_gates_only },
              ]}
            />
          </Form.Item>

          <Form.Item name="ai_session_mode" hidden initialValue="isolated_attempt_sessions">
            <Input />
          </Form.Item>

          <Form.Item
            name="work_branch"
            label={t('schedule.fieldWorkBranch')}
            extra={workBranchBlocked ? t('schedule.workBranchBlockedMultiPr') : undefined}
          >
            <Input
              placeholder={t('schedule.placeholderWorkBranch')}
              disabled={workBranchBlocked}
            />
          </Form.Item>

          <Form.Item
            name="cron_expr"
            label={t('schedule.fieldCronExpression')}
            rules={[{ required: true, message: t('schedule.validationSpecifyCron') }]}
          >
            <Input placeholder="0 */30 * * * *" />
          </Form.Item>

          <Form.Item
            name="timezone"
            label={t('schedule.fieldTimezone')}
            rules={[{ required: true, message: t('schedule.validationSpecifyTimezone') }]}
            initialValue={SCHEDULE_DEFAULT_TIMEZONE}
          >
            <Input />
          </Form.Item>

          <Form.Item
            name="overlap_strategy"
            label={t('schedule.fieldOverlapStrategy')}
            tooltip={t('schedule.overlapPolicyHint')}
            extra={t('schedule.configChangeCancelsPending')}
            initialValue="skip"
            rules={[{ required: true, message: t('schedule.validationSelectOverlapStrategy') }]}
          >
            <Select
              options={[
                { value: 'skip', label: overlapLabelMap.skip },
                { value: 'queue_one', label: overlapLabelMap.queue_one },
                { value: 'start_anyway', label: overlapLabelMap.start_anyway },
              ]}
            />
          </Form.Item>
        </div>

        {overlapStrategy === 'start_anyway' && vm.allowParallelRuns === false && (
          <Alert type="warning" showIcon message={t('schedule.startAnywayBlockedWarning')}
            style={{ marginBottom: 16 }} />
        )}

        <Form.Item
          name="feature_request"
          label={t('schedule.fieldFeatureRequest')}
          rules={[{ required: true, message: t('schedule.validationDescribeFeatureRequest') }]}
        >
          <Input.TextArea rows={5} />
        </Form.Item>

        <OptionalEnvironmentFields requiredKeys={requiredEnvVars} keys={vm.gatePreflight.nodes.flatMap(
          node => node.active_adapters.flatMap(adapter => adapter.referenced_env_keys || []))} />
        {requiredEnvVars.length > 0 && (
          <Card size="small" title={t('schedule.fieldEnvironment')} loading={flowDetailsLoading} style={{ marginTop: 8 }}>
            {requiredEnvVars.map((key) => (
              <Form.Item
                key={key}
                label={envVariableLabel(vm.envFields, key)}
                name={['env', key]}
                rules={[
                  { required: true, whitespace: true, message: t('schedule.envValueRequired', { key }) },
                ]}
              >
                <Input placeholder={envVariableHint(vm.envFields, key)} />
              </Form.Item>
            ))}
          </Card>
        )}
      </Form>
    </Modal>
  );
}
