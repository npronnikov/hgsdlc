/** Фильтр overrides только по выбранным alias'ам. Порт из Schedule.jsx:111. */
export function buildRepositoryBranchOverrides(
  overrides: Record<string, string> | undefined,
  selectedAliases: string[] | undefined,
): Record<string, unknown> {
  const selected = new Set(Array.isArray(selectedAliases) ? selectedAliases : []);
  const result = Object.fromEntries(
    Object.entries(overrides || {})
      .map(([alias, branch]) => [String(alias || '').trim(), String(branch || '').trim()])
      .filter(([alias, branch]) => alias && branch && selected.has(alias)),
  );
  return Object.keys(result).length > 0 ? { repository_branch_overrides: result } : {};
}
