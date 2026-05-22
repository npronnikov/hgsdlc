/**
 * Витрина домена runtime/run-detail.
 *
 * Декомпозиция GOD-файла frontend/src/components/run/NodeDetailPanel.jsx (1565 строк)
 * на 5 state-less секций + композитор NodeDetailPanel. См. README в ui/NodeDetailPanel.tsx.
 *
 *   - model/  — типы + чистые утилиты (parseCanonicalSkillRef, normalizeStepSummary,
 *               buildProducedArtifactRows, path/glob helpers, ...)
 *   - api/    — машинная граница ui→api: все apiRequest только здесь
 *   - hooks/  — useNodeDetail (state+data) + useRunPublishActions (POST retry/recover)
 *   - ui/     — композитор + секции
 */

export * from './model';
export * from './api';
export * from './hooks';
export * from './ui';
