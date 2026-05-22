/**
 * Общая launch-лексика домена runtime: типы, которыми обмениваются run-launch
 * и schedule. Канон здесь, а не в run-launch/model, чтобы sibling-фичи брали
 * типы с доменного уровня, а не через бочку другой фичи.
 */

/** Бранч-оверрайды вида { [alias]: 'branch' }. */
export type RepositoryBranchOverrides = Record<string, string>;

/** Маппинг flow-alias → project-alias для multirepository flows. */
export type RepositoryAliasMapping = Record<string, string>;

/** Опция селекта проекта/flow. */
export interface NamedOption {
  value: string;
  label: string;
}

export interface FlowOption extends NamedOption {
  canonicalName: string;
}
