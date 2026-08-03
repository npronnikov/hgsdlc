/**
 * Построители путей к рантайм-страницам. Перенесено из frontend/src/auth/roleModel.js
 * (getRunsListPath / getRunDetailPath) — это path-builders, не RBAC-функции,
 * поэтому живут в lib, а не в rbac.
 */

type Params = Record<string, string | number | null | undefined>;

function buildPath(pathname: string, params: Params = {}): string {
  const searchParams = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value === null || value === undefined || value === '') continue;
    searchParams.set(key, String(value));
  }
  const query = searchParams.toString();
  return query ? `${pathname}?${query}` : pathname;
}

export function getRunsListPath(params: Params = {}): string {
  return buildPath('/run-console', params);
}

/**
 * Run detail маршрут зависит от роли: PRODUCT_OWNER идут через /product-pipeline,
 * остальные через /run-console. Сохранено дословно из roleModel.js:99.
 */
export function getRunDetailPath(
  user: { roles?: string[] } | null | undefined,
  runId: string,
  params: Params = {},
): string {
  const isProductOwner = user?.roles?.includes('PRODUCT_OWNER') ?? false;
  return buildPath(isProductOwner ? '/product-pipeline' : '/run-console', {
    ...params,
    runId,
  });
}
