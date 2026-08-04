/**
 * FlowSection — секция выбора flow на странице RunLaunch.
 * Порт 1:1 из frontend/src/pages/RunLaunch.jsx:659-707 (flow-select-row + artifacts repository select).
 *
 * В исходном JSX блок "Map aliases" располагается в той же run-launch-flow-select-row;
 * здесь оставлен только flow-select + artifacts repository select — alias-mapping рендерится
 * отдельно в RepoSection по образцу v1 (там же, в project-overrides).
 *
 * R9 DOM-контракт: классы `run-launch-flow-select-row`, `run-launch-flow-item`,
 * `run-launch-flow-artifacts-item` сохранены дословно.
 */

import { Form, Select } from 'antd';
import type { UseRunLaunchResult } from '../hooks';

interface FlowSectionProps {
  vm: UseRunLaunchResult;
}

export function FlowSection({ vm }: FlowSectionProps): JSX.Element {
  const {
    form,
    flowOptions,
    selectedFlowId,
    handleFlowChange,
    showProjectArtifactsRepositorySelect,
    selectedProjectAliasOptionsForArtifacts,
  } = vm;
  void form; // form прокинут через FormProvider в композиторе; не используется напрямую
  return (
    <div className="run-launch-flow-select-row">
      <Form.Item
        label="Flow"
        name="flow_id"
        className="run-launch-control-item run-launch-flow-item"
        rules={[{ required: true, message: 'Select flow' }]}
      >
        <Select
          options={flowOptions}
          value={selectedFlowId || undefined}
          placeholder="Select a Flow to launch"
          showSearch
          optionFilterProp="label"
          filterOption={(input, option) => {
            const query = input.toLowerCase();
            return (option?.canonicalName || '').toLowerCase().includes(query);
          }}
          onChange={handleFlowChange}
        />
      </Form.Item>
      {showProjectArtifactsRepositorySelect && (
        <Form.Item
          label="Repository to store project scoped artifacts"
          name="flow_repository_alias"
          className="run-launch-control-item run-launch-flow-artifacts-item"
          rules={[{ required: true, message: 'Select repository for project artifacts' }]}
        >
          <Select
            options={selectedProjectAliasOptionsForArtifacts}
            placeholder="Select repository alias"
          />
        </Form.Item>
      )}
    </div>
  );
}
