import { useEffect, useState } from 'react';
import {
  createScmProvider, getFirstRunStatus, getRuntimeSettings, getScmProviderConfigs,
  repairCatalog, updateCatalogSettings, type FirstRunStatus,
} from '../api/settingsApi';
import type { ProviderFormValues, RuntimeSettingsData, ScmProviderConfig, SettingsFormValues } from '../model';

interface SetupData {
  status: FirstRunStatus;
  runtime: RuntimeSettingsData;
  providers: ScmProviderConfig[];
}

export type CatalogSource = Pick<SettingsFormValues, 'catalog_repo_url' | 'catalog_default_branch' | 'catalog_scm_provider_id'>;

export function useFirstRunStatus(enabled: boolean): FirstRunStatus | null | undefined {
  const [status, setStatus] = useState<FirstRunStatus | null>();
  useEffect(() => {
    if (!enabled) return;
    const controller = new AbortController();
    getFirstRunStatus(controller.signal).then(
      (value) => { if (!controller.signal.aborted) setStatus(value); },
      () => { if (!controller.signal.aborted) setStatus(null); },
    );
    return () => controller.abort();
  }, [enabled]);
  return enabled ? status : null;
}

export function useFirstRunSetup(enabled: boolean) {
  const [data, setData] = useState<SetupData | null>();
  const [attempt, setAttempt] = useState(0);

  useEffect(() => {
    if (!enabled) return;
    const controller = new AbortController();
    setData(undefined);
    Promise.all([getFirstRunStatus(controller.signal), getRuntimeSettings(), getScmProviderConfigs(controller.signal)])
      .then(
        ([status, runtime, providers]) => { if (!controller.signal.aborted) setData({ status, runtime, providers }); },
        () => { if (!controller.signal.aborted) setData(null); },
      );
    return () => controller.abort();
  }, [attempt, enabled]);

  async function addProvider(values: ProviderFormValues): Promise<ScmProviderConfig> {
    const provider = await createScmProvider(values);
    setData((current) => current && {
      ...current,
      providers: [...current.providers, provider],
      status: { ...current.status, scm_configured: current.status.scm_configured || provider.enabled === true },
    });
    return provider;
  }

  function saveRuntime(runtime: RuntimeSettingsData) {
    setData((current) => current && {
      ...current,
      runtime,
      status: { ...current.status, agent_configured: Boolean(runtime.default_coding_model) },
    });
  }

  function saveModel(model: string, status: FirstRunStatus) {
    setData((current) => current && {
      ...current,
      runtime: { ...current.runtime, default_coding_model: model },
      status,
    });
  }

  async function importCatalog(source: CatalogSource) {
    await updateCatalogSettings(source);
    setData((current) => current && { ...current, runtime: { ...current.runtime, ...source } });
    const result = await repairCatalog('pull_remote');
    const status = await getFirstRunStatus();
    setData((current) => current && { ...current, status });
    return { result, status };
  }

  return { data, retry: () => setAttempt((value) => value + 1), addProvider, saveRuntime, saveModel, importCatalog };
}
