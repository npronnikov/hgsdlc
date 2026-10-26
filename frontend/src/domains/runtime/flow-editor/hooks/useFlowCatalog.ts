/**
 * useFlowCatalog — срез skills/subagents/MCP каталога для NodeEditPanel.
 *
 * Загружает /skills, /subagents и /settings/mcp-servers один раз и предоставляет
 * отфильтрованные опции (по coding_agent/lifecycle) и исходные каталоги
 * (для description-сниппетов).
 *
 * Срез из useFlowEditor.js (loadSkillsCatalog/loadSubagentsCatalog +
 * filteredSkills/filteredSubagents/skillOptions/subagentOptions).
 */

import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';

import { message } from '@shared/index';

import { queryMcpServers, querySkills, querySubagents } from '../api';
import type { CatalogItem, SelectOption } from '../../lib/types';

export interface UseFlowCatalogDeps {
  codingAgent: string;
  canManageCatalog: boolean;
}

export interface UseFlowCatalogResult {
  skillsCatalog: CatalogItem[];
  subagentsCatalog: CatalogItem[];
  mcpServersCatalog: CatalogItem[];
  skillOptions: SelectOption[];
  subagentOptions: SelectOption[];
  mcpServerOptions: SelectOption[];
  mcpServersLoaded: boolean;
  reload: () => void;
}

export function useFlowCatalog({ codingAgent, canManageCatalog }: UseFlowCatalogDeps): UseFlowCatalogResult {
  const { t } = useTranslation();
  const [skillsCatalog, setSkillsCatalog] = useState<CatalogItem[]>([]);
  const [subagentsCatalog, setSubagentsCatalog] = useState<CatalogItem[]>([]);
  const [mcpServersCatalog, setMcpServersCatalog] = useState<CatalogItem[]>([]);
  const [mcpServersLoaded, setMcpServersLoaded] = useState(false);

  useEffect(() => {
    let cancelled = false;
    setMcpServersLoaded(false);
    void querySkills(canManageCatalog)
      .then((skills) => {
        if (!cancelled) setSkillsCatalog(skills);
      })
      .catch((err: unknown) => {
        if (!cancelled) message.errorFrom(err, t('flowEditor.toastFailedLoadCatalog'));
      });
    void querySubagents(canManageCatalog)
      .then((subagents) => {
        if (!cancelled) setSubagentsCatalog(subagents);
      })
      .catch((err: unknown) => {
        if (!cancelled) message.errorFrom(err, t('flowEditor.toastFailedLoadCatalog'));
      });
    void queryMcpServers()
      .then((mcpServers) => {
        if (cancelled) return;
        setMcpServersCatalog(mcpServers);
        setMcpServersLoaded(true);
      })
      .catch((err: unknown) => {
        if (!cancelled) message.errorFrom(err, t('flowEditor.toastFailedLoadCatalog'));
      });
    return () => {
      cancelled = true;
    };
  }, [canManageCatalog, t]);

  const skillOptions = useMemo<SelectOption[]>(() => {
    const filtered = skillsCatalog.filter(
      (skill) => (!codingAgent || skill.codingAgent === codingAgent)
        && (skill.lifecycleStatus == null || skill.lifecycleStatus === 'active'),
    );
    // Черновики выбирать МОЖНО: иначе автор скилла не может обкатать его на прогоне,
    // пока скилл не опубликован. Публикацию флоу с draft-ссылкой отбраковывает бэкенд
    // (FlowService.validateReferences), а Problems bar подсвечивает это заранее.
    return filtered.map((skill) => ({
      value: skill.canonical,
      label: `${skill.name} · ${skill.version}${skill.scope === 'team' ? ' (team)' : ''}`
        + (skill.status === 'published' ? '' : ` · ${t('flowEditor.catalogDraftSuffix')}`),
    }));
  }, [skillsCatalog, codingAgent, t]);

  const subagentOptions = useMemo<SelectOption[]>(() => {
    const filtered = subagentsCatalog.filter(
      (subagent) => (!codingAgent || subagent.codingAgent === codingAgent)
        && (subagent.lifecycleStatus == null || subagent.lifecycleStatus === 'active'),
    );
    return filtered.map((subagent) => ({
      value: subagent.canonical,
      label: `${subagent.name} · ${subagent.version}${subagent.scope === 'team' ? ' (team)' : ''}`
        + (subagent.status === 'published' ? '' : ` · ${t('flowEditor.catalogDraftSuffix')}`),
    }));
  }, [subagentsCatalog, codingAgent, t]);

  const mcpServerOptions = useMemo<SelectOption[]>(() => (
    mcpServersCatalog.map((server) => ({
      value: server.canonical,
      label: `${server.canonical}${server.transport ? ` · ${server.transport}` : ''}`,
      disabled: server.enabled === false,
    }))
  ), [mcpServersCatalog]);

  const reload = (): void => {
    setMcpServersLoaded(false);
    void querySkills(canManageCatalog)
      .then(setSkillsCatalog)
      .catch((err: unknown) => {
        message.errorFrom(err, t('flowEditor.toastFailedLoadCatalog'));
      });
    void querySubagents(canManageCatalog)
      .then(setSubagentsCatalog)
      .catch((err: unknown) => {
        message.errorFrom(err, t('flowEditor.toastFailedLoadCatalog'));
      });
    void queryMcpServers()
      .then((mcpServers) => {
        setMcpServersCatalog(mcpServers);
        setMcpServersLoaded(true);
      })
      .catch((err: unknown) => {
        message.errorFrom(err, t('flowEditor.toastFailedLoadCatalog'));
      });
  };

  return {
    skillsCatalog,
    subagentsCatalog,
    mcpServersCatalog,
    skillOptions,
    subagentOptions,
    mcpServerOptions,
    mcpServersLoaded,
    reload,
  };
}
