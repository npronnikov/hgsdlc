import js from '@eslint/js';
import tseslint from 'typescript-eslint';
import react from 'eslint-plugin-react';
import reactHooks from 'eslint-plugin-react-hooks';
import importPlugin from 'eslint-plugin-import';
import globals from 'globals';

// Плоский конфиг. Реальные баги (rules-of-hooks, циклы, границы архитектуры) — ошибки;
// стилевые/exhaustive-deps — предупреждения. Машинные границы — из 05-decision.md §5.6:
//   * чужой домен импортируется только через витрину @domains/<name>;
//   * ui не зовёт сеть напрямую; model остаётся чистой (без api/React).
export default tseslint.config(
  { ignores: ['dist/**', 'node_modules/**'] },
  js.configs.recommended,
  ...tseslint.configs.recommended,
  {
    files: ['src/**/*.{ts,tsx}'],
    languageOptions: {
      ecmaVersion: 2022,
      sourceType: 'module',
      parserOptions: { ecmaFeatures: { jsx: true } },
      globals: { ...globals.browser },
    },
    settings: {
      react: { version: 'detect' },
      'import/resolver': {
        typescript: { project: './tsconfig.json' },
        node: true,
      },
    },
    plugins: {
      react,
      'react-hooks': reactHooks,
      import: importPlugin,
    },
    rules: {
      'react/jsx-uses-vars': 'error',
      'react/react-in-jsx-scope': 'off',
      'react/prop-types': 'off',
      'react-hooks/rules-of-hooks': 'error',
      'react-hooks/exhaustive-deps': 'warn',
      'import/no-cycle': ['error', { maxDepth: 6 }],
      '@typescript-eslint/no-unused-vars': ['warn', {
        argsIgnorePattern: '^_',
        varsIgnorePattern: '^_',
        caughtErrorsIgnorePattern: '^_',
      }],
      'no-empty': ['warn', { allowEmptyCatch: true }],

      // === Машинные границы архитектуры (05-decision.md §5.6) ===
      // Междоменная: чужой домен импортируется только через витрину — домен
      // (@domains/<name>), фича/под-домен (@domains/<name>/<feature>) или доменный lib
      // (@domains/<name>/lib). Глубокий импорт во внутренности (слой api/hooks/model/ui,
      // файл внутри слоя или файл под lib) запрещён для ВСЕХ доменов одним regex.
      // Внутридоменные импорты идут по бочкам, поэтому правило бьёт ровно по кросс-доменным
      // глубоким импортам; тесты exempt (см. блок для *.test.* ниже).
      'no-restricted-imports': ['error', {
        patterns: [{
          regex: '^@domains/[^/]+/([^/]+/(api|hooks|model|ui)(/.*)?|lib/.+)$',
          message: 'Глубокий импорт во внутренности чужого домена запрещён — только через витрину @domains/<name> (домен), @domains/<name>/<feature> (фича/под-домен) или @domains/<name>/lib (05-decision.md §5.6).',
        }],
      }],
      // Послойная: ui не лезет в сеть; model — чистая.
      'import/no-restricted-paths': ['error', {
        zones: [
          {
            target: 'src/domains/**/ui/**',
            from: 'src/domains/**/api/**',
            message: 'ui не должен импортировать api напрямую — через hooks (05-decision.md §5.6).',
          },
          {
            target: 'src/domains/**/ui/**',
            from: 'src/shared/api/**',
            message: 'ui не должен импортировать сетевой слой напрямую — через hooks (05-decision.md §5.6).',
          },
          {
            target: 'src/domains/**/model/**',
            from: 'src/domains/**/api/**',
            message: 'model должен быть чистым — не импортирует api (05-decision.md §5.6).',
          },
          {
            target: 'src/domains/**/model/**',
            from: 'src/shared/api/**',
            message: 'model должен быть чистым — не импортирует сетевой слой (05-decision.md §5.6).',
          },
        ],
      }],
    },
  },
  {
    files: ['src/**/*.{test,spec}.{ts,tsx}'],
    languageOptions: { globals: { ...globals.node } },
  },
  {
    // Тесты мокают api-слой напрямую (vi.mock('@shared/api/request')) — это не нарушение
    // послойности, а инструмент тестирования. Разрешаем импорт из ui/api в *.test.* файлах.
    files: ['src/**/*.{test,spec}.{ts,tsx}'],
    rules: {
      'import/no-restricted-paths': 'off',
      'no-restricted-imports': 'off',
    },
  },
);
