/**
 * FlowGenerationStage — state-less блок генерации (composer + project/flow selectors + run).
 * Порт дословный render-блока `.vp-composer-shell` (when not running) из ProductPipelineMvp.jsx.
 */

import { Button, Input, Select } from 'antd';
import { ApartmentOutlined, AppstoreOutlined, CaretRightOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { PipelineProject, PipelineFlow } from '../hooks';

const { TextArea } = Input;

interface FlowGenerationStageProps {
  task: string;
  onTaskChange: (value: string) => void;
  onPressEnter: (event: { shiftKey: boolean; preventDefault: () => void }) => void;
  projects: PipelineProject[];
  flows: PipelineFlow[];
  selectedProject: string | null;
  setSelectedProject: (value: string | null) => void;
  selectedFlow: string | null;
  setSelectedFlow: (value: string | null) => void;
  launching: boolean;
  hasRepository: boolean;
  onStartRun: () => void;
}

export function FlowGenerationStage({
  task,
  onTaskChange,
  onPressEnter,
  projects,
  flows,
  selectedProject,
  setSelectedProject,
  selectedFlow,
  setSelectedFlow,
  launching,
  hasRepository,
  onStartRun,
}: FlowGenerationStageProps): JSX.Element {
  const { t } = useTranslation();
  const projectOptions = projects.map((item) => ({
    value: item.id,
    label: (
      <span className="vp-select-option-label" title={item.name || item.id}>
        {item.name || item.id}
      </span>
    ),
  }));
  const flowOptions = flows.map((item) => {
    const labelText = item.title || item.canonical_name || item.flow_id;
    return {
      value: item.flow_id,
      label: (
        <span className="vp-select-option-label" title={labelText}>
          {labelText}
        </span>
      ),
    };
  });

  return (
    <>
      <TextArea
        value={task}
        onChange={(event) => onTaskChange(event.target.value)}
        onPressEnter={(event) =>
          onPressEnter({
            shiftKey: event.shiftKey,
            preventDefault: () => event.preventDefault(),
          })
        }
        placeholder={t('pipeline.askAnything')}
        autoSize={{ minRows: 2, maxRows: 2 }}
        className="vp-entry-input"
      />

      <div className="vp-composer-controls">
        <div className="vp-tool-row">
          <div className="vp-select-shell vp-select-shell-project">
            <AppstoreOutlined />
            <Select
              value={selectedProject || undefined}
              options={projectOptions}
              onChange={setSelectedProject}
              placeholder={t('pipeline.selectProject')}
              style={{ width: '100%' }}
              className="vp-inline-select"
              popupClassName="vp-select-dropdown"
              optionLabelProp="label"
              showSearch={false}
              variant="borderless"
            />
          </div>
          <div className="vp-select-shell vp-select-shell-flow">
            <ApartmentOutlined />
            <Select
              value={selectedFlow || undefined}
              options={flowOptions}
              onChange={setSelectedFlow}
              placeholder={t('pipeline.selectFlow')}
              style={{ width: '100%' }}
              className="vp-inline-select"
              popupClassName="vp-select-dropdown"
              optionLabelProp="label"
              showSearch={false}
              variant="borderless"
            />
          </div>
        </div>

        <Button
          type="primary"
          shape="circle"
          icon={<CaretRightOutlined />}
          className="vp-run-icon-btn is-run"
          onClick={onStartRun}
          disabled={!task.trim() || !selectedProject || !selectedFlow || !hasRepository || launching}
          aria-label={t('pipeline.run')}
        />
      </div>
    </>
  );
}
