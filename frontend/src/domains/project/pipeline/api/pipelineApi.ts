export interface PipelineProject {
  id: string;
  name?: string;
  repositories?: { repo_url?: string; alias?: string; default_branch?: string }[] | null;
  [key: string]: unknown;
}

export interface PipelineFlow {
  flow_id: string;
  canonical_name?: string;
  version?: string;
  title?: string;
  coding_agent?: string | null;
  status?: string;
  lifecycle_status?: string;
  flow_yaml?: string;
  multirepository?: boolean;
  [key: string]: unknown;
}
