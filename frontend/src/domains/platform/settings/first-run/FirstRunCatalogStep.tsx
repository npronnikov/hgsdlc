import { useState } from 'react';
import { Button, Form, Input, Select } from 'antd';
import { useTranslation } from 'react-i18next';
import { ApiRequestError, formatErrorMessage } from '@shared/index';
import type { FirstRunStatus } from '../api/settingsApi';
import { DEFAULT_CATALOG_REPO_URL } from '../lib/settingsDefaults';
import type { CatalogRepairResult, RuntimeSettingsData, ScmProviderConfig } from '../model';
import type { CatalogSource } from './useFirstRunSetup';

interface ImportReport {
  result: CatalogRepairResult;
  status: FirstRunStatus;
}

export function FirstRunCatalogStep({ runtime, providers, providerId, importCatalog, onFinished }: {
  runtime: RuntimeSettingsData;
  providers: ScmProviderConfig[];
  providerId?: string;
  importCatalog: (source: CatalogSource) => Promise<ImportReport>;
  onFinished: () => void;
}): JSX.Element {
  const { t } = useTranslation();
  const [form] = Form.useForm<CatalogSource>();
  const [report, setReport] = useState<ImportReport>();
  const [importError, setImportError] = useState<string>();
  const [busy, setBusy] = useState(false);
  const fallbackProvider = providers.find((provider) => provider.id === providerId) ?? providers[0];
  const initialProvider = providers.find((provider) => provider.id === runtime.catalog_scm_provider_id) ?? fallbackProvider;

  function clearResult() {
    setReport(undefined);
    setImportError(undefined);
  }

  async function submit(values: CatalogSource) {
    setBusy(true);
    clearResult();
    try {
      setReport(await importCatalog({
        ...values,
        catalog_repo_url: values.catalog_repo_url.trim(),
        catalog_default_branch: values.catalog_default_branch.trim(),
      }));
    } catch (error) {
      setImportError(error instanceof ApiRequestError && error.code === 'catalog_pr_pending'
        ? t('settingsPage.catalogPrPending')
        : formatErrorMessage(t('settingsPage.failedRepairCatalog'), error));
    } finally {
      setBusy(false);
    }
  }

  const result = report?.result;
  const errors = result?.errors ?? [];
  const completed = result?.status === 'completed' || result?.status === 'completed_with_errors';
  return (
    <Form
      form={form}
      layout="vertical"
      disabled={busy}
      onFinish={(values) => void submit(values)}
      onValuesChange={clearResult}
      initialValues={{
        catalog_repo_url: runtime.catalog_repo_url,
        catalog_default_branch: runtime.catalog_default_branch || runtime.coding_agent || 'main',
        catalog_scm_provider_id: initialProvider?.id,
      }}
    >
      <Button
        type="link"
        className="first-run-sample"
        onClick={() => {
          form.setFieldsValue({
            catalog_repo_url: DEFAULT_CATALOG_REPO_URL,
            catalog_default_branch: runtime.coding_agent || 'qwen',
          });
          clearResult();
        }}
      >
        {t('firstRun.useSample')}
      </Button>
      <Form.Item
        label={t('settingsPage.repositoryUrl')}
        name="catalog_repo_url"
        rules={[{ required: true, whitespace: true }]}
      >
        <Input placeholder="https://git.example.com/team/catalog.git" />
      </Form.Item>
      <div className="first-run-fields">
        <Form.Item label={t('settingsPage.defaultBranch')} name="catalog_default_branch" rules={[{ required: true, whitespace: true }]}>
          <Input />
        </Form.Item>
        <Form.Item label={t('settingsPage.scmProvider')} name="catalog_scm_provider_id" rules={[{ required: true }]}>
          <Select options={providers.map((provider) => ({ value: provider.id, label: provider.name }))} />
        </Form.Item>
      </div>
      {importError && <p className="first-run-error" role="alert">{importError}</p>}
      <div aria-live="polite">
        {result && (
          <div className="first-run-import-summary">
            <strong>{t(result.status === 'running' ? 'settingsPage.catalogRepairAlreadyRunning'
              : !completed ? 'settingsPage.catalogRepairFailed'
                : errors.length || result.status === 'completed_with_errors'
                  ? 'settingsPage.catalogRepairCompletedWithErrors' : 'firstRun.catalogImported')}</strong>
            {completed && (
              <>
                <p>{t('settingsPage.repairScannedSummary', {
                  flows: result.scanned_flows ?? 0,
                  skills: result.scanned_skills ?? 0,
                  subagents: result.scanned_subagents ?? 0,
                })}</p>
                {!report.status.compatible_flow && <p>{t('firstRun.noCompatibleFlow')}</p>}
              </>
            )}
            {result.status === 'failed' && result.message && <p>{result.message}</p>}
            {errors.length > 0 && (
              <ul className="first-run-errors">
                {errors.slice(0, 5).map((error, index) => (
                  <li key={index}>{error.path} {error.message}</li>
                ))}
              </ul>
            )}
          </div>
        )}
      </div>
      <div className="first-run-actions">
        {report && completed && !report.status.catalog_empty ? (
          <Button type="primary" onClick={onFinished}>
            {t('firstRun.finish')}
          </Button>
        ) : (
          <Button type="primary" htmlType="submit" loading={busy}>{t('firstRun.import')}</Button>
        )}
      </div>
    </Form>
  );
}
