/**
 * useProjectRules — состояние и actions для редактора project rules
 * (bootstrap markdown + OCC resource_version + load-template).
 *
 * Порт из frontend/src/pages/ProjectRules.jsx:38-105 (loadProjectRules /
 * saveProjectRules / loadRulesTemplate). UI живёт в ProjectRulesSection.tsx.
 */

import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';

import { message, useServerFeedback, type ServerFeedback } from '@shared/index';

import {
  getProjectRules,
  updateProjectRules,
  getProjectRulesTemplate,
  type ProjectRulesState,
} from '../api';

export interface ProjectRulesTemplateOption {
  key: string;
  labelKey: string;
  agentName: string;
}

export const PROJECT_RULES_TEMPLATE_OPTIONS: ProjectRulesTemplateOption[] = [
  { key: 'claude', labelKey: 'projectSettings.bootstrapTemplateClaude', agentName: 'Claude' },
  { key: 'qwen', labelKey: 'projectSettings.bootstrapTemplateQwen', agentName: 'Qwen' },
  { key: 'gigacode', labelKey: 'projectSettings.bootstrapTemplateGigacode', agentName: 'Gigacode' },
  { key: 'codex', labelKey: 'projectSettings.bootstrapTemplateCodex', agentName: 'Codex' },
  { key: 'opencode', labelKey: 'projectSettings.bootstrapTemplateOpencode', agentName: 'OpenCode' },
];

export interface UseProjectRulesResult {
  loading: boolean;
  saving: boolean;
  templateLoading: boolean;
  rulesBootstrapMarkdown: string;
  generatedRepositoryRulesMarkdown: string;
  resourceVersion: number;
  loadedTemplateLabel: string;
  loadedTemplateTargetFile: string;
  setRulesBootstrapMarkdown: (value: string) => void;
  saveProjectRules: () => Promise<void>;
  loadRulesTemplate: (provider: string) => Promise<void>;
  /** Персистентная диагностика сохранения правил (сводка). */
  saveFeedback: ServerFeedback;
}

export type ProjectRulesSaved = (projectId: string, previousVersion: number, savedVersion: number) => void;

export function useProjectRules(
  projectId: string | undefined,
  onRulesSaved?: ProjectRulesSaved,
): UseProjectRulesResult {
  const { t } = useTranslation();
  const saveFeedback = useServerFeedback();
  const currentProjectIdRef = useRef(projectId);
  currentProjectIdRef.current = projectId;
  const mountedRef = useRef(false);
  const projectSessionRef = useRef(0);
  const [loading, setLoading] = useState<boolean>(true);
  const [saving, setSaving] = useState<boolean>(false);
  const [templateLoading, setTemplateLoading] = useState<boolean>(false);
  const [resourceVersion, setResourceVersion] = useState<number>(0);
  const [rulesBootstrapMarkdown, setRulesBootstrapMarkdown] = useState<string>('');
  const [generatedRepositoryRulesMarkdown, setGeneratedRepositoryRulesMarkdown] = useState<string>('');
  const [loadedTemplateLabel, setLoadedTemplateLabel] = useState<string>('');
  const [loadedTemplateTargetFile, setLoadedTemplateTargetFile] = useState<string>('');

  useEffect(() => {
    mountedRef.current = true;
    return () => { mountedRef.current = false; };
  }, []);

  useEffect(() => {
    projectSessionRef.current += 1;
  }, [projectId]);

  useEffect(() => {
    setSaving(false);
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
        setLoadedTemplateLabel('');
        setLoadedTemplateTargetFile('');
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
    const feedbackToken = saveFeedback.begin();
    const session = projectSessionRef.current;
    const isCurrentSession = () => mountedRef.current && currentProjectIdRef.current === projectId
      && projectSessionRef.current === session;
    setSaving(true);
    try {
      const state = await updateProjectRules(projectId, {
        rules_bootstrap_markdown: rulesBootstrapMarkdown,
        resource_version: resourceVersion,
      });
      if (currentProjectIdRef.current === projectId) {
        onRulesSaved?.(projectId, resourceVersion, state.resource_version);
      }
      if (!isCurrentSession()) return;
      setRulesBootstrapMarkdown(state.rules_bootstrap_markdown);
      setGeneratedRepositoryRulesMarkdown(state.generated_repository_rules_markdown || generatedRepositoryRulesMarkdown);
      setResourceVersion(state.resource_version);
      saveFeedback.clear();
      message.success(t('projectSettings.rulesSaved'));
    } catch (err) {
      if (isCurrentSession()) {
        saveFeedback.fail(feedbackToken, err);
        message.errorFrom(err, t('projectSettings.failedSaveRules'));
      }
    } finally {
      if (isCurrentSession()) setSaving(false);
    }
  }, [projectId, rulesBootstrapMarkdown, resourceVersion, generatedRepositoryRulesMarkdown, onRulesSaved, t, saveFeedback]);

  const loadRulesTemplate = useCallback(async (provider: string): Promise<void> => {
    if (!projectId) return;
    setTemplateLoading(true);
    try {
      const tpl = await getProjectRulesTemplate(projectId, provider);
      setRulesBootstrapMarkdown(tpl.template);
      const agentName = PROJECT_RULES_TEMPLATE_OPTIONS.find((item) => item.key === provider)?.agentName;
      setLoadedTemplateLabel(agentName ?? '');
      setLoadedTemplateTargetFile(tpl.target_file ?? '');
      message.success(t('projectSettings.bootstrapTemplateLoaded'));
    } catch (err) {
      message.errorFrom(err, t('projectSettings.failedLoadTemplate'));
    } finally {
      setTemplateLoading(false);
    }
  }, [projectId, t]);

  return {
    saveFeedback,
    loading,
    saving,
    templateLoading,
    rulesBootstrapMarkdown,
    generatedRepositoryRulesMarkdown,
    resourceVersion,
    loadedTemplateLabel,
    loadedTemplateTargetFile,
    setRulesBootstrapMarkdown,
    saveProjectRules,
    loadRulesTemplate,
  };
}
