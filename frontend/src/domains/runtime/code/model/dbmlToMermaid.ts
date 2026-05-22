import { Parser } from '@dbml/core';

/**
 * Перенос frontend/src/components/code/dbmlToMermaid.js — pure function.
 * Парсит DBML-схему и рендерит её как Mermaid erDiagram.
 * Типы @dbml/core типизированы минимально (локальные интерфейсы) — реальная структура
 * Database динамическая, и жёсткая привязка к внутренним типам пакета хрупка.
 */

/** Минимальное описание типа DBML-поля (используется только sanitize). */
interface DbmlFieldType {
  type_name?: string;
  typeName?: string;
}

interface DbmlField {
  name?: string;
  type?: DbmlFieldType;
  pk?: unknown;
  unique?: unknown;
}

interface DbmlIndex {
  columns?: Array<{ text?: string } | string>;
}

interface DbmlTable {
  name?: string;
  fields?: DbmlField[];
  indexes?: DbmlIndex[];
}

interface DbmlRefEndpoint {
  tableName?: string;
  relation?: string;
}

interface DbmlRef {
  endpoints?: DbmlRefEndpoint[];
}

interface DbmlEnum {
  name?: string;
}

interface DbmlSchema {
  tables?: DbmlTable[];
  refs?: DbmlRef[];
  enums?: DbmlEnum[];
}

interface DbmlDatabase {
  schemas?: DbmlSchema[];
}

interface DbmlParseError {
  diags?: Array<{
    message?: string;
    location?: { start?: { line?: number; column?: number } };
  }>;
  message?: string;
}

function sanitizeIdentifier(name: unknown): string {
  return String(name ?? '').replace(/[^A-Za-z0-9_]/g, '_') || 'table';
}

function mermaidFieldType(fieldType?: DbmlFieldType): string {
  const raw = (fieldType?.type_name || fieldType?.typeName || 'string').toString();
  // mermaid erDiagram field types must be a single token without spaces/parentheses.
  return raw.replace(/[^A-Za-z0-9_]/g, '_') || 'string';
}

function relationSymbol(relation?: string): string {
  // DBML relation tokens: '1' (one), '*' (many), etc. Mermaid ER cardinality:
  // one-and-only-one: ||   zero-or-many: o{   one-or-many: |{   zero-or-one: o|
  switch (relation) {
    case '1':
      return '||';
    case '*':
      return 'o{';
    default:
      return '||';
  }
}

/**
 * Extracts a human-readable message from a @dbml/core parse failure.
 * The parser throws a `CompilerError` that is NOT `instanceof Error` and whose
 * `.message` is `undefined` — the actual diagnostics live in `err.diags[]`.
 */
function describeParseError(err: unknown): string {
  const e = err as DbmlParseError;
  const diags = e?.diags;
  if (Array.isArray(diags) && diags.length > 0) {
    return diags
      .map((d) => {
        const line = d?.location?.start?.line;
        const column = d?.location?.start?.column;
        const where = line != null && column != null ? ` (line ${line}, column ${column})` : '';
        return `${d?.message || 'Unknown error'}${where}`;
      })
      .join('; ');
  }
  if (err instanceof Error && err.message) {
    return err.message;
  }
  return String(err);
}

export interface DbmlToMermaidResult {
  chart: string;
  warnings: string[];
}

/**
 * Parses DBML source into a Mermaid `erDiagram` definition. Unsupported DBML constructs
 * (enum blocks, composite/complex indexes, table groups) are skipped and reported as
 * warnings instead of failing the whole preview.
 */
export function dbmlToMermaid(dbmlSource: string): DbmlToMermaidResult {
  const parser = new Parser();
  let database: DbmlDatabase;
  try {
    database = parser.parse(dbmlSource, 'dbml') as DbmlDatabase;
  } catch (err) {
    throw new Error(`DBML parse error: ${describeParseError(err)}`);
  }

  const warnings: string[] = [];
  const schema = database?.schemas?.[0];
  const tables = schema?.tables || [];
  const refs = schema?.refs || [];
  const enums = schema?.enums || [];

  if (enums.length > 0) {
    warnings.push(`Skipped ${enums.length} enum definition(s) — not representable in erDiagram.`);
  }

  const lines = ['erDiagram'];

  for (const table of tables) {
    const tableName = sanitizeIdentifier(table.name);
    lines.push(`  ${tableName} {`);
    for (const field of table.fields || []) {
      const type = mermaidFieldType(field.type);
      const fieldName = sanitizeIdentifier(field.name);
      const attrs: string[] = [];
      if (field.pk) attrs.push('PK');
      if (field.unique) attrs.push('UK');
      const suffix = attrs.length > 0 ? ` ${attrs.join(',')}` : '';
      lines.push(`    ${type} ${fieldName}${suffix}`);
    }
    lines.push('  }');

    const compositeIndexes = (table.indexes || []).filter(
      (ix) => (ix.columns || []).length > 1,
    );
    if (compositeIndexes.length > 0) {
      warnings.push(
        `Skipped ${compositeIndexes.length} composite index(es) on table "${table.name}" — not representable in erDiagram.`,
      );
    }
  }

  for (const ref of refs) {
    const endpoints = ref.endpoints || [];
    if (endpoints.length !== 2) {
      warnings.push('Skipped a ref with unsupported endpoint count (expected exactly 2).');
      continue;
    }
    const [from, to] = endpoints;
    const fromTable = sanitizeIdentifier(from?.tableName);
    const toTable = sanitizeIdentifier(to?.tableName);
    const fromSymbol = relationSymbol(from?.relation);
    const toSymbol = relationSymbol(to?.relation);
    lines.push(`  ${toTable} ${toSymbol}--${fromSymbol} ${fromTable} : "has"`);
  }

  return { chart: lines.join('\n'), warnings };
}
