/**
 * useFlowCatalog — срез skills/subagents каталога для NodeEditPanel.
 *
 * Загружает /skills и /subagents один раз и предоставляет отфильтрованные
 * опции (по coding_agent/lifecycle) и исходные каталоги (для description-сниппетов).
 *
 * Срез из useFlowEditor.js (loadSkillsCatalog/loadSubagentsCatalog +
 * filteredSkills/filteredSubagents/skillOptions/subagentOptions).
 */

import { useEffect, useMemo, useState } from 'react';

import { message } from '@shared/index';

import { querySkills, querySubagents } from '../api';
import type { CatalogItem, SelectOption } from '../../lib/types';

export interface UseFlowCatalogDeps {
  codingAgent: string;
}

export interface UseFlowCatalogResult {
  skillsCatalog: CatalogItem[];
  subagentsCatalog: CatalogItem[];
  skillOptions: SelectOption[];
  subagentOptions: SelectOption[];
  reload: () => void;
}

export function useFlowCatalog({ codingAgent }: UseFlowCatalogDeps): UseFlowCatalogResult {
  const [skillsCatalog, setSkillsCatalog] = useState<CatalogItem[]>([]);
  const [subagentsCatalog, setSubagentsCatalog] = useState<CatalogItem[]>([]);

  useEffect(() => {
    let cancelled = false;
    Promise.all([querySkills(), querySubagents()])
      .then(([skills, subagents]) => {
        if (cancelled) return;
        setSkillsCatalog(skills);
        setSubagentsCatalog(subagents);
      })
      .catch((err: unknown) => {
        if (cancelled) return;
        message.errorFrom(err, 'Failed to load catalog');
      });
    return () => {
      cancelled = true;
    };
  }, []);

  const skillOptions = useMemo<SelectOption[]>(() => {
    const filtered = skillsCatalog.filter(
      (skill) => (!codingAgent || skill.codingAgent === codingAgent)
        && (skill.lifecycleStatus == null || skill.lifecycleStatus === 'active'),
    );
    return filtered.map((skill) => ({
      value: skill.canonical,
      label: `${skill.name} · ${skill.version}${skill.scope === 'team' ? ' (team)' : ''}`,
      disabled: skill.status !== 'published',
    }));
  }, [skillsCatalog, codingAgent]);

  const subagentOptions = useMemo<SelectOption[]>(() => {
    const filtered = subagentsCatalog.filter(
      (subagent) => (!codingAgent || subagent.codingAgent === codingAgent)
        && (subagent.lifecycleStatus == null || subagent.lifecycleStatus === 'active'),
    );
    return filtered.map((subagent) => ({
      value: subagent.canonical,
      label: `${subagent.name} · ${subagent.version}${subagent.scope === 'team' ? ' (team)' : ''}`,
      disabled: subagent.status !== 'published',
    }));
  }, [subagentsCatalog, codingAgent]);

  const reload = (): void => {
    Promise.all([querySkills(), querySubagents()])
      .then(([skills, subagents]) => {
        setSkillsCatalog(skills);
        setSubagentsCatalog(subagents);
      })
      .catch((err: unknown) => {
        message.errorFrom(err, 'Failed to load catalog');
      });
  };

  return {
    skillsCatalog,
    subagentsCatalog,
    skillOptions,
    subagentOptions,
    reload,
  };
}
