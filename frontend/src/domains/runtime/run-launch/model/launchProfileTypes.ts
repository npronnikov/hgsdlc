/**
 * launchProfileTypes — чистые типы конфигураций запуска уровня проекта.
 * Живут в model (не в api): model обязан быть чистым от сети (05-decision §5.6),
 * а тип нужен сразу трём слоям — model (применение в форму), hooks (поиск/сейв)
 * и витрине домена (кросс-доменное потребление настройками проекта).
 */

export interface LaunchProfileBindingHealth {
  node_id: string;
  adapter_id: string;
  display_name?: string;
  status: 'ok' | 'disabled' | 'missing';
}

export interface ProjectLaunchProfile {
  id: string;
  project_id: string;
  project_name: string | null;
  name: string;
  flow_canonical_name: string;
  flow_repository_alias: string | null;
  publish_mode: string;
  gate_mode: string;
  external_gate_bindings: Record<string, string>;
  flow_status: 'ok' | 'missing' | 'unpublished' | 'retired';
  repository_alias_status: 'ok' | 'missing' | 'unset';
  bindings_health: LaunchProfileBindingHealth[];
  created_by: string;
  created_at: string;
  updated_at: string;
  resource_version: number;
  shared_with_product_owner: boolean;
  product_owner_repository_alias: string | null;
}

export interface SaveLaunchProfilePayload {
  name: string;
  flow_canonical_name: string;
  flow_repository_alias: string | null;
  publish_mode: string;
  gate_mode: string;
  external_gate_bindings: Record<string, string>;
  expected_resource_version: number | null;
}
