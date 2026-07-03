import { describe, it, expect } from 'vitest';
import { dbmlToMermaid } from './dbmlToMermaid.js';

describe('dbmlToMermaid', () => {
  it('конвертирует простые таблицы и связь в mermaid erDiagram', () => {
    const dbml = `
Table users {
  id int [pk]
  email varchar
}

Table posts {
  id int [pk]
  user_id int
  title varchar
}

Ref: posts.user_id > users.id
`;
    const { chart, warnings } = dbmlToMermaid(dbml);
    expect(chart).toMatch(/^erDiagram/);
    expect(chart).toContain('users');
    expect(chart).toContain('posts');
    expect(chart).toContain('||--o{');
    expect(warnings).toEqual([]);
  });

  it('невалидный DBML бросает понятную ошибку, а не падает молча', () => {
    expect(() => dbmlToMermaid('Table { garbage')).toThrow(/DBML parse error/);
  });

  it('enum-блоки игнорируются с предупреждением, но не роняют преобразование', () => {
    const dbml = `
Enum status {
  active
  inactive
}

Table users {
  id int [pk]
  status status
}
`;
    const { chart, warnings } = dbmlToMermaid(dbml);
    expect(chart).toMatch(/^erDiagram/);
    expect(chart).toContain('users');
    expect(warnings.some((w) => /enum/i.test(w))).toBe(true);
  });

  it('помечает unique-поля маркером UK и предупреждает про composite index', () => {
    const dbml = `
Table members {
  id int [pk]
  email varchar [unique]
  org_id int

  indexes {
    (org_id, email)
  }
}
`;
    const { chart, warnings } = dbmlToMermaid(dbml);
    expect(chart).toMatch(/^erDiagram/);
    expect(chart).toContain('UK');
    expect(warnings.some((w) => /index/i.test(w))).toBe(true);
  });
});
