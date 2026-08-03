/**
 * Реэкспорт env-утилит из @shared/lib/envVariables (R7: один источник).
 * Канон переехал в shared (3+ домена потребителя), здесь оставлена витрина
 * для обратной совместимости потребителей внутри flow-editor.
 */

export { collectRequiredEnvVarsFromNodes, buildEnvObject } from '@shared/lib/envVariables';
