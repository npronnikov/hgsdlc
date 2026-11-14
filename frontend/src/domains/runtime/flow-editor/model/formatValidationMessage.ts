import type { TFunction } from 'i18next';
import { toRussianError } from '@shared/lib/errorMessages';

export function formatValidationMessage(raw: string, t: TFunction): string {
  const message = raw.replace(/^Node [^:]+:\s*/i, '');
  const required = /^(\$[^:]*): required property ['"]([^'"]+)['"] not found/.exec(message);
  if (required) return t('flowDiagnostics.required', { field: required[2] });
  const missing = /^(\$[^:]*): is missing but it is required$/.exec(message);
  if (missing) return t('flowDiagnostics.required', { field: missing[1] });
  const type = /^(\$[^:]*): (?:[^,]+ found, )?([^,]+) expected$/.exec(message);
  if (type) return t('flowDiagnostics.type', { field: type[1], type: type[2] });
  const assignment = /^invalid (\w+) value=(.+)$/s.exec(message);
  if (assignment) return t('flowDiagnostics.assignment', { field: assignment[1], value: assignment[2] });
  const gate = /^external_gate node requires ([\w.]+):/.exec(message);
  if (gate) return t('flowDiagnostics.gateRequired', { field: gate[1] });
  return toRussianError(message, message);
}
