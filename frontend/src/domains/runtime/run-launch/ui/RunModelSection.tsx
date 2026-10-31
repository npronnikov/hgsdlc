import { Alert, Button, Form, Select, Spin } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatErrorMessage } from '@shared/index';
import type { UseRunLaunchResult } from '../hooks';
import { FieldHelp } from './FieldHelp';

export function RunModelSection({ vm }: { vm: UseRunLaunchResult }): JSX.Element {
  const { t } = useTranslation();
  const preflight = vm.modelPreflight;
  if (!vm.selectedProjectId || !vm.selectedFlowCanonical) return <></>;

  if (preflight.loading && !preflight.data) {
    return <Spin size="small" tip={t('runLaunch.modelsLoading')} />;
  }
  if (preflight.error) {
    // ApiRequestError.message уже несёт «код: сообщение» бэкенда — показываем его
    // целиком, а не статичную generic-фразу
    const reason = formatErrorMessage('', preflight.error, { maxReasonLength: 400 });
    return (
      <Alert
        type="error"
        showIcon
        message={t('runLaunch.modelsUnavailable')}
        description={reason || undefined}
        action={<Button size="small" onClick={preflight.retry}>{t('common.retry')}</Button>}
      />
    );
  }
  return (
    <div className="run-launch-model-section">
      <div className="run-launch-field-heading">
        <label htmlFor="run_model" className="run-launch-required-label">
          {t('runLaunch.fieldRunModel')}
        </label>
        <FieldHelp
          label={t('runLaunch.runModelHelpLabel')}
          description={t('runLaunch.fieldRunModelExtra')}
        />
      </div>
      <Form.Item
        name="run_model"
        rules={[{ required: true, message: t('runLaunch.validationSelectRunModel') }]}
      >
        <Select
          loading={preflight.loading}
          options={(preflight.data?.available_models || []).map((model) => ({
            value: model.model_id,
            label: model.name ? `${model.name} (${model.model_id})` : model.model_id,
            title: model.description || undefined,
          }))}
        />
      </Form.Item>
      {(preflight.data?.unavailable_model_nodes.length || 0) > 0 && (
        <Alert
          type="warning"
          showIcon
          message={t('runLaunch.modelsUnavailableNodes', {
            count: preflight.data?.unavailable_model_nodes.length,
          })}
        />
      )}
    </div>
  );
}
