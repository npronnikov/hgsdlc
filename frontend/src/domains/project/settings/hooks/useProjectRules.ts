/**
 * useProjectRules — состояние и actions для редактора project rules
 * (bootstrap markdown + OCC resource_version).
 *
 * Порт из frontend/src/pages/ProjectRules.jsx:38-105 (loadProjectRules /
 * saveProjectRules). UI живёт в ProjectRulesSection.tsx.
 */

import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';

import { message } from '@shared/index';

import {
  getProjectRules,
  updateProjectRules,
  type ProjectRulesState,
} from '../api';

export interface UseProjectRulesResult {
  loading: boolean;
  saving: boolean;
  rulesBootstrapMarkdown: string;
  generatedRepositoryRulesMarkdown: string;
  resourceVersion: number;
  setRulesBootstrapMarkdown: (value: string) => void;
  saveProjectRules: () => Promise<void>;
}

export function useProjectRules(projectId: string | undefined): UseProjectRulesResult {
  const { t } = useTranslation();
  const [loading, setLoading] = useState<boolean>(true);
  const [saving, setSaving] = useState<boolean>(false);
  const [resourceVersion, setResourceVersion] = useState<number>(0);
  const [rulesBootstrapMarkdown, setRulesBootstrapMarkdown] = useState<string>('');
  const [generatedRepositoryRulesMarkdown, setGeneratedRepositoryRulesMarkdown] = useState<string>('');

  useEffect(() => {
    if (!projectId) {
      setLoading(false);
      return;
    }
    let active = true;
    const load = async (): Promise<void> => {
      setLoading(true);
      try {
        const state: ProjectRulesState = await getProjectRules(projectId);
        if (!active) return;
        setRulesBootstrapMarkdown(state.rules_bootstrap_markdown);
        setGeneratedRepositoryRulesMarkdown(state.generated_repository_rules_markdown);
        setResourceVersion(state.resource_version);
      } catch (err) {
        if (!active) return;
        message.errorFrom(err, t('projectSettings.failedLoadRules'));
      } finally {
        if (active) setLoading(false);
      }
    };
    void load();
    return () => {
      active = false;
    };
  }, [projectId, t]);

  const saveProjectRules = useCallback(async (): Promise<void> => {
    if (!projectId) return;
    setSaving(true);
    try {
      const state = await updateProjectRules(projectId, {
        rules_bootstrap_markdown: rulesBootstrapMarkdown,
        resource_version: resourceVersion,
      });
      setRulesBootstrapMarkdown(state.rules_bootstrap_markdown);
      setGeneratedRepositoryRulesMarkdown(state.generated_repository_rules_markdown || generatedRepositoryRulesMarkdown);
      setResourceVersion(state.resource_version);
      message.success(t('projectSettings.rulesSaved'));
    } catch (err) {
      message.errorFrom(err, t('projectSettings.failedSaveRules'));
    } finally {
      setSaving(false);
    }
  }, [projectId, rulesBootstrapMarkdown, resourceVersion, generatedRepositoryRulesMarkdown, t]);

  return {
    loading,
    saving,
    rulesBootstrapMarkdown,
    generatedRepositoryRulesMarkdown,
    resourceVersion,
    setRulesBootstrapMarkdown,
    saveProjectRules,
  };
}
