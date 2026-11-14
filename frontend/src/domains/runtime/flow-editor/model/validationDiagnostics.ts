import { isMap, isSeq, LineCounter, parseDocument } from 'yaml';
import type { TFunction } from 'i18next';
import type { ValidationIssue } from '../../lib/types';

/** Syntax positions belong to the exact editor buffer, never the previous graph. */
export function readYamlDiagnostics(yaml: string, t: TFunction) {
  const lineCounter = new LineCounter();
  const document = parseDocument(yaml, { lineCounter, prettyErrors: false });
  const issues: ValidationIssue[] = document.errors.map(error => {
    const position = lineCounter.linePos(error.pos[0]);
    const closing = /end with a ([\]}])|Missing closing (["'])quote/.exec(error.message);
    const explanation = closing ? t('flowDiagnostics.missingClosing', { symbol: closing[1] ?? closing[2] })
      : t(`flowDiagnostics.syntax.${error.code}`, { defaultValue: error.message });
    const reason = explanation === error.message ? explanation : `${explanation} (${error.message})`;
    return {
      message: t('flowDiagnostics.syntaxAt', { line: position.line, column: position.col, reason }),
      yamlPosition: { line: position.line, column: position.col }, yamlSource: yaml,
    };
  });
  const nodes = isMap(document.contents) ? document.get('nodes', true) : undefined;
  const nodeIds = isSeq(nodes) ? nodes.items.map(item => {
    const id = isMap(item) ? item.get('id') : undefined;
    return typeof id === 'string' ? id : undefined;
  }) : [];
  return { issues, nodeIds };
}

export function serverValidationIssue(message: string, nodeIds: Array<string | undefined>): ValidationIssue {
  const explicit = /^Node ([^:]+):/i.exec(message)?.[1]
    ?? /\bon node: ([^\s:]+)(?:\s|$)/i.exec(message)?.[1];
  const index = /\$\.nodes\[(\d+)\]/.exec(message)?.[1];
  // Legacy validators put the owning node before an optional target/path.
  const legacy = /(?:node|execution_context|produced_artifacts|expected_mutations|retry_policy|human_input|human_approval|external_gate|\w+_refs)/i.test(message)
    ? /: ([^\s:]+)(?: ->|$)/.exec(message)?.[1] : undefined;
  const nodeId = explicit ?? (index !== undefined ? nodeIds[Number(index)] : undefined)
    ?? (legacy && nodeIds.includes(legacy) ? legacy : undefined);
  return { message, ...(nodeId ? { nodeId } : {}), fromServer: true };
}
