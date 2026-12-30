import { useEffect, useRef, useState } from 'react';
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

export function FirstRunCatalogStep({ runtime, providers, providerId, catalogConfigured, importCatalog, onBack, onBusyChange, onContinue, onExit }: {
  runtime: RuntimeSettingsData;
  providers: ScmProviderConfig[];
  providerId?: string;
  catalogConfigured: boolean;
  importCatalog: (source: CatalogSource) => Promise<ImportReport>;
  onBack: () => void;
  onBusyChange: (busy: boolean) => void;
  onContinue: (skip: boolean) => void;
  onExit: () => void;
}): JSX.Element {
  const { t } = useTranslation();
  const [form] = Form.useForm<CatalogSource>();
  const [report, setReport] = useState<ImportReport>();
  const [importError, setImportError] = useState<string>();
  const [busy, setBusy] = useState(false);
  const [edited, setEdited] = useState(false);
  const fallbackProvider = providers.find((provider) => provider.id === providerId) ?? providers[0];
  const initialProvider = providers.find((provider) => provider.id === runtime.catalog_scm_provider_id) ?? fallbackProvider;
  const previousProvider = useRef(initialProvider?.id);

  useEffect(() => {
    if (initialProvider?.id !== previousProvider.current && form.getFieldValue('catalog_scm_provider_id') === previousProvider.current) {
      form.setFieldValue('catalog_scm_provider_id', initialProvider?.id);
    }
    previousProvider.current = initialProvider?.id;
  }, [form, initialProvider?.id]);

  function clearResult() {
    setReport(undefined);
    setImportError(undefined);
  }

  async function submit(values: CatalogSource) {
    setBusy(true);
    onBusyChange(true);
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
      onBusyChange(false);
    }
  }

  const result = report?.result;
  const errors = result?.errors ?? [];
  const completed = result?.status === 'completed' || result?.status === 'completed_with_errors';
  const hasErrors = errors.length > 0 || result?.status === 'completed_with_errors';
  const imported = completed && !hasErrors && !report?.status.catalog_empty;
  const failed = Boolean(importError || (report && !imported && result?.status !== 'running'));
  function summary() {
    if (result?.status === 'running') return t('settingsPage.catalogRepairAlreadyRunning');
    if (completed && hasErrors) return t('settingsPage.catalogRepairCompletedWithErrors');
    return t(imported ? 'firstRun.catalogImported' : 'settingsPage.catalogRepairFailed');
  }

  const canContinue = imported || (catalogConfigured && !edited && !report && !importError);
  return (
    <Form
      form={form}
      layout="vertical"
      disabled={busy}
      onFinish={(values) => void submit(values)}
      onValuesChange={() => {
        setEdited(true);
        clearResult();
      }}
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
          setEdited(true);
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
            <strong>{summary()}</strong>
            {completed && (
              <p>{t('settingsPage.repairScannedSummary', {
                flows: result.scanned_flows ?? 0,
                skills: result.scanned_skills ?? 0,
                subagents: result.scanned_subagents ?? 0,
              })}</p>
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
      {failed && <p>{t('firstRun.catalogWarning')}</p>}
      <div className="first-run-actions">
        <Button className="first-run-back" onClick={onBack}>{t('firstRun.back')}</Button>
        {!imported && (
          <Button type={canContinue ? 'default' : 'primary'} htmlType="submit" loading={busy}>{t(failed ? 'common.retry' : 'firstRun.import')}</Button>
        )}
        {failed && (
          <>
            <Button onClick={onExit}>{t('firstRun.exit')}</Button>
            <Button onClick={() => onContinue(true)}>{t('firstRun.skipCatalog')}</Button>
          </>
        )}
        {canContinue && (
          <Button type="primary" onClick={() => onContinue(false)}>
            {t('firstRun.continue')}
          </Button>
        )}
      </div>
    </Form>
  );
}
