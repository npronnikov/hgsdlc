// Чистые форматтеры/резолверы для BenchmarkLab (вынесены из pages/BenchmarkLab.jsx, H2).
// Без JSX и состояния — изолированно тестируются.

export const ACTIVE_BENCHMARK_RUN_STATUSES = ['CREATED', 'RUNNING', 'WAITING_COMPARISON', 'WAITING_GATE', 'WAITING_PUBLISH', 'PUBLISH_FAILED'];

export function formatBenchmarkVerdictLabel(verdict, run) {
  const hasArtifactB = Boolean(run?.artifact_id_b);
  if (verdict === 'SKILL_USEFUL') return hasArtifactB ? `Run A better (${run?.artifact_id || 'A'})` : 'Skill useful';
  if (verdict === 'SKILL_NOT_HELPFUL') return hasArtifactB ? `Run B better (${run?.artifact_id_b || 'B'})` : 'Skill not helpful';
  if (verdict === 'NEUTRAL') return hasArtifactB ? 'Tie / Skip' : 'Neutral / Skip';
  return verdict || '—';
}

export function formatDate(value) {
  if (!value) return '—';
  try {
    return new Intl.DateTimeFormat('ru-RU', { dateStyle: 'short', timeStyle: 'short' }).format(new Date(value));
  } catch (_) {
    return String(value);
  }
}

export function verdictColor(verdict) {
  if (!verdict) return 'default';
  if (verdict === 'SKILL_USEFUL') return 'success';
  if (verdict === 'SKILL_NOT_HELPFUL') return 'error';
  return 'default';
}

export function benchmarkRunStatusColor(status) {
  const normalized = String(status || '').toUpperCase();
  if (normalized === 'COMPLETED') return 'success';
  if (normalized === 'FAILED') return 'error';
  if (normalized === 'RUNNING' || normalized === 'CREATED') return 'processing';
  if (normalized === 'WAITING_COMPARISON' || normalized === 'WAITING_GATE' || normalized === 'WAITING_PUBLISH') return 'warning';
  if (normalized === 'PUBLISH_FAILED') return 'error';
  return 'default';
}

export function shortId(id) {
  if (!id) return '—';
  return String(id).slice(0, 8);
}

export function formatWithoutArtifactShort(artifactType) {
  if (artifactType === 'SKILL') return 'w/o skill';
  if (artifactType === 'RULE') return 'w/o rule';
  return 'w/o artifact';
}

export function formatNoArtifactLabel(artifactType) {
  if (artifactType === 'SKILL') return 'no skill';
  if (artifactType === 'RULE') return 'no rule';
  return 'no artifact';
}

export function normalizeId(value) {
  const text = String(value || '').trim();
  return text ? text.toLowerCase() : null;
}

export function isCommentForRun(commentRunId, runRef, benchmarkRunId) {
  const commentId = normalizeId(commentRunId);
  if (!commentId) return true;
  const runId = normalizeId(runRef);
  const benchId = normalizeId(benchmarkRunId);
  if (runId && commentId === runId) return true;
  if (benchId && commentId === benchId) return true;
  return false;
}

export function normalizeLineComments(value) {
  if (!Array.isArray(value)) return [];
  return value.reduce((acc, item) => {
    const path = String(item?.path || '').trim();
    const side = String(item?.side || '').toUpperCase();
    const benchmarkRunId = normalizeId(item?.benchmark_run_id);
    const runIdRaw = normalizeId(item?.run_id);
    const runId = runIdRaw && runIdRaw !== benchmarkRunId ? runIdRaw : null;
    const line = Number(item?.line || 0);
    const text = String(item?.text || '').trim();
    if (!path || (side !== 'A' && side !== 'B') || !Number.isInteger(line) || line < 1 || !text) {
      return acc;
    }
    acc.push({
      id: item?.id ? String(item.id) : `${benchmarkRunId || 'benchmark'}:${runId || side}:${path}:${line}`,
      benchmark_run_id: benchmarkRunId,
      run_id: runId,
      path,
      side,
      line,
      text,
      created_at: item?.created_at || new Date().toISOString(),
    });
    return acc;
  }, []);
}

export function parseLineCommentsJson(raw) {
  if (typeof raw !== 'string' || raw.trim() === '') {
    return [];
  }
  try {
    return normalizeLineComments(JSON.parse(raw));
  } catch {
    return [];
  }
}

export function toLineCommentsJson(comments) {
  return JSON.stringify(normalizeLineComments(comments));
}

export function parseMajor(version) {
  if (!version) return null;
  const [major] = String(version).split('.');
  const parsed = Number.parseInt(major, 10);
  return Number.isFinite(parsed) ? parsed : null;
}

export function isUuidLike(value) {
  return /^[0-9a-f]{8}-[0-9a-f]{4}-[1-5][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(String(value || '').trim());
}

export function resolveReadableVersion(artifactVersion) {
  if (!artifactVersion) return '';
  const direct = String(
    artifactVersion.version_display
    || artifactVersion.version_label
    || artifactVersion.version
    || '',
  ).trim();
  if (direct && !isUuidLike(direct)) {
    return direct;
  }
  const canonical = String(artifactVersion.canonical_name || '').trim();
  if (canonical.includes('@')) {
    const fromCanonical = canonical.split('@').pop()?.trim();
    if (fromCanonical) {
      return fromCanonical;
    }
  }
  return direct || '';
}

export function resolveVersionLabelById(versions, versionId) {
  if (!versionId) return null;
  const normalizedId = String(versionId);
  const version = (versions || []).find((item) => String(item.version_id || '') === normalizedId);
  return resolveReadableVersion(version) || null;
}

export function resolveEffectiveVersionId(selectedVersionId, versions) {
  const normalizedSelected = selectedVersionId ? String(selectedVersionId) : null;
  if (normalizedSelected) {
    const exists = (versions || []).some((item) => String(item.version_id || '') === normalizedSelected);
    if (exists) {
      return normalizedSelected;
    }
  }
  const latest = (versions || []).find((item) => item?.version_id);
  return latest?.version_id || null;
}

export function detectLanguage(path) {
  if (!path) return 'plaintext';
  const lower = path.toLowerCase();
  if (lower.endsWith('.md') || lower.endsWith('.markdown')) return 'markdown';
  if (lower.endsWith('.java')) return 'java';
  if (lower.endsWith('.kt')) return 'kotlin';
  if (lower.endsWith('.js') || lower.endsWith('.jsx')) return 'javascript';
  if (lower.endsWith('.ts') || lower.endsWith('.tsx')) return 'typescript';
  if (lower.endsWith('.json')) return 'json';
  if (lower.endsWith('.yml') || lower.endsWith('.yaml')) return 'yaml';
  if (lower.endsWith('.xml')) return 'xml';
  if (lower.endsWith('.html')) return 'html';
  if (lower.endsWith('.css') || lower.endsWith('.scss')) return 'css';
  if (lower.endsWith('.sql')) return 'sql';
  if (lower.endsWith('.sh')) return 'shell';
  if (lower.endsWith('.py')) return 'python';
  return 'plaintext';
}

export function toTreeData(files) {
  const root = {};
  files.forEach((file) => {
    const parts = String(file.path || '').split('/').filter(Boolean);
    if (parts.length === 0) return;
    let node = root;
    parts.forEach((part, index) => {
      if (!node[part]) node[part] = { __children: {}, __path: null };
      if (index === parts.length - 1) node[part].__path = file.path;
      node = node[part].__children;
    });
  });

  const buildNodes = (obj, prefix = '') => Object.keys(obj)
    .sort((a, b) => a.localeCompare(b))
    .map((name) => {
      const item = obj[name];
      const key = item.__path || `${prefix}/${name}`;
      const children = buildNodes(item.__children, key);
      return {
        key,
        title: name,
        children: children.length > 0 ? children : undefined,
        isLeaf: !!item.__path,
      };
    });

  return buildNodes(root);
}

export function formatBytes(value) {
  const size = Number(value || 0);
  if (!Number.isFinite(size) || size <= 0) {
    return '0 B';
  }
  if (size < 1024) {
    return `${size} B`;
  }
  const units = ['KB', 'MB', 'GB'];
  let current = size / 1024;
  let idx = 0;
  while (current >= 1024 && idx < units.length - 1) {
    current /= 1024;
    idx += 1;
  }
  return `${current.toFixed(current >= 10 || idx === 0 ? 1 : 2)} ${units[idx]}`;
}

export function isFileDifferent(file) {
  if (!file) return false;
  const existsA = Boolean(file.exists_a);
  const existsB = Boolean(file.exists_b);
  if (existsA !== existsB) return true;
  if (!existsA && !existsB) return false;

  const binaryA = Boolean(file.binary_a);
  const binaryB = Boolean(file.binary_b);
  if (binaryA !== binaryB) return true;
  if (binaryA && binaryB) {
    return Number(file.size_bytes_a || 0) !== Number(file.size_bytes_b || 0);
  }

  const contentA = String(file.content_a || '');
  const contentB = String(file.content_b || '');
  return contentA !== contentB;
}
