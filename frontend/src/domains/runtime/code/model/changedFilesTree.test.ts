import { describe, expect, it } from 'vitest';
import { buildChangedTree, changedFilePackage, type ChangedTreeNode } from './changedFilesTree';
import type { CodeChange } from './types';

function collectLeaves(nodes: ChangedTreeNode[]): ChangedTreeNode[] {
  const leaves: ChangedTreeNode[] = [];
  for (const node of nodes) {
    if (node.kind === 'file') leaves.push(node);
    else leaves.push(...collectLeaves(node.children || []));
  }
  return leaves;
}

describe('buildChangedTree', () => {
  it('строит вложенную иерархию каталогов и листьев из плоских путей', () => {
    const changes: CodeChange[] = [
      { path: 'src/main/App.java', status: 'modified' },
      { path: 'src/test/AppTest.java', status: 'added' },
      { path: 'README.md', status: 'modified' },
    ];
    const tree = buildChangedTree(changes);
    // README.md — лист в корне; src — каталог с двумя ветками.
    const rootFiles = tree.filter((node) => node.kind === 'file').map((node) => node.name);
    expect(rootFiles).toEqual(['README.md']);
    const src = tree.find((node) => node.kind === 'dir' && node.name === 'src');
    expect(src).toBeDefined();
    // main/test содержат файлы → не схлопываются, остаются отдельными каталогами.
    expect((src?.children || []).map((node) => node.name).sort()).toEqual(['main', 'test']);
  });

  it('каждый изменённый файл попадает ровно в один лист, неизменённых файлов нет', () => {
    const changes: CodeChange[] = [
      { path: 'backend/src/main/java/ru/hgd/sdlc/App.java', status: 'modified' },
      { path: 'backend/src/main/java/ru/hgd/sdlc/util/Helper.java', status: 'added' },
      { path: 'frontend/app/page.tsx', repo_alias: 'front', repo_path: 'app/page.tsx', status: 'modified' },
    ];
    const tree = buildChangedTree(changes);
    const leaves = collectLeaves(tree);
    expect(leaves).toHaveLength(3);
    expect(leaves.map((leaf) => leaf.change?.path).sort()).toEqual([
      'backend/src/main/java/ru/hgd/sdlc/App.java',
      'backend/src/main/java/ru/hgd/sdlc/util/Helper.java',
      'frontend/app/page.tsx',
    ]);
    // Дубликаты путей не дублируют листья.
    const withDup = buildChangedTree([...changes, { path: 'backend/src/main/java/ru/hgd/sdlc/App.java', status: 'modified' }]);
    expect(collectLeaves(withDup)).toHaveLength(3);
  });

  it('учитывает алиас-префикс мульти-репо: дерево строится от путей внутри репозитория', () => {
    const changes: CodeChange[] = [
      { path: 'front/app/page.tsx', repo_alias: 'front', status: 'modified' },
      { path: 'front/app/ui/button.tsx', repo_alias: 'front', status: 'added' },
    ];
    const tree = buildChangedTree(changes, 'front');
    // Алиас не должен становиться корневым каталогом дерева.
    expect(tree).toHaveLength(1);
    expect(tree[0]?.kind).toBe('dir');
    expect(tree[0]?.name).toBe('app');
    expect(collectLeaves(tree).map((leaf) => leaf.path).sort()).toEqual(['app/page.tsx', 'app/ui/button.tsx']);
  });

  it('приоритет repo_path над path без алиаса', () => {
    const tree = buildChangedTree([
      { path: 'repo/actual/inside/repo.ts', repo_path: 'inside/repo.ts', repo_alias: 'repo', status: 'modified' },
    ], 'repo');
    expect(tree).toHaveLength(1);
    expect(tree[0]?.name).toBe('inside');
    expect(collectLeaves(tree)[0]?.name).toBe('repo.ts');
  });

  it('схлопывает одноузловые цепочки каталогов в один узел', () => {
    const tree = buildChangedTree([{ path: 'src/main/java/ru/hgd/sdlc/App.java', status: 'modified' }]);
    // src/main/java/ru/hgd/sdlc — одна цепочка до файла.
    expect(tree).toHaveLength(1);
    expect(tree[0]?.kind).toBe('dir');
    expect(tree[0]?.name).toBe('src/main/java/ru/hgd/sdlc');
    expect(tree[0]?.path).toBe('src/main/java/ru/hgd/sdlc');
    expect(tree[0]?.children).toHaveLength(1);
    expect(tree[0]?.children?.[0]?.name).toBe('App.java');
  });

  it('не схлопывает каталог, в котором есть файлы или несколько веток', () => {
    const tree = buildChangedTree([
      { path: 'src/main/App.java', status: 'modified' },
      { path: 'src/main/java/Deep.java', status: 'added' },
    ]);
    // src→main — одноузловая цепочка, схлопывается в 'src/main'; дальше main
    // содержит файл App.java и каталог java → остановка схлопывания.
    expect(tree[0]?.name).toBe('src/main');
    expect(tree[0]?.children?.map((node) => node.name)).toEqual(['java', 'App.java']);
  });

  it('пустой набор даёт пустое дерево', () => {
    expect(buildChangedTree([])).toEqual([]);
    expect(buildChangedTree(null as unknown as CodeChange[])).toEqual([]);
  });

  it('каталоги идут перед файлами, порядок — алфавитный без учёта регистра', () => {
    const tree = buildChangedTree([
      { path: 'zeta.ts', status: 'modified' },
      { path: 'Beta/b.ts', status: 'modified' },
      { path: 'alpha.ts', status: 'modified' },
      { path: 'Gamma/g.ts', status: 'modified' },
    ]);
    expect(tree.map((node) => node.name)).toEqual(['Beta', 'Gamma', 'alpha.ts', 'zeta.ts']);
  });
});

describe('changedFilePackage', () => {
  it('возвращает каталог-происхождение со слэсом на конце', () => {
    expect(changedFilePackage({ path: 'backend/src/main/java/ru/hgd/sdlc/App.java', repo_alias: 'backend' }, 'backend'))
      .toBe('src/main/java/ru/hgd/sdlc/');
  });

  it('для файла в корне репозитория package пуст', () => {
    expect(changedFilePackage({ path: 'backend/README.md', repo_alias: 'backend' }, 'backend')).toBe('');
    expect(changedFilePackage({ path: 'README.md' })).toBe('');
  });

  it('срезает алиас-префикс, когда repo_path отсутствует', () => {
    expect(changedFilePackage({ path: 'front/app/page.tsx', repo_alias: 'front' }, 'front')).toBe('app/');
  });

  it('приоритет repo_path', () => {
    expect(changedFilePackage({ path: 'repo/deep/nested/file.ts', repo_path: 'nested/file.ts', repo_alias: 'repo' }, 'repo'))
      .toBe('nested/');
  });
});
