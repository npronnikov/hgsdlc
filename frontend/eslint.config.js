import js from '@eslint/js';
import globals from 'globals';
import react from 'eslint-plugin-react';
import reactHooks from 'eslint-plugin-react-hooks';
import importPlugin from 'eslint-plugin-import';

// Flat-config (M3). Цель — ловить реальные баги (нарушения правил хуков,
// циклические зависимости) как ошибки, а стилевые/exhaustive-deps замечания —
// как warnings, чтобы конфиг был внедряем без вала ошибок на легаси-коде.
export default [
  {
    ignores: ['dist/**', 'node_modules/**', 'src/**/*.test.mjs'],
  },
  js.configs.recommended,
  {
    files: ['src/**/*.{js,jsx}'],
    languageOptions: {
      ecmaVersion: 2022,
      sourceType: 'module',
      parserOptions: {
        ecmaFeatures: { jsx: true },
      },
      globals: {
        ...globals.browser,
      },
    },
    settings: {
      react: { version: 'detect' },
    },
    plugins: {
      react,
      'react-hooks': reactHooks,
      import: importPlugin,
    },
    rules: {
      // Компоненты, используемые только внутри JSX, не считаем «unused»
      'react/jsx-uses-vars': 'error',
      'react/jsx-uses-react': 'off',
      // --- реальные баги: ошибки ---
      'react-hooks/rules-of-hooks': 'error',
      'import/no-cycle': ['error', { maxDepth: 6 }],
      'no-undef': 'error',
      // --- качество: предупреждения (легаси-долг) ---
      'react-hooks/exhaustive-deps': 'warn',
      'no-unused-vars': ['warn', {
        args: 'after-used',
        argsIgnorePattern: '^_',
        varsIgnorePattern: '^_',
        caughtErrors: 'all',
        caughtErrorsIgnorePattern: '^_',
      }],
      'no-empty': ['warn', { allowEmptyCatch: true }],
      // JSX-runtime: import React не обязателен, отключаем устаревшие правила
      'react/react-in-jsx-scope': 'off',
      'react/prop-types': 'off',
    },
  },
  // Тест-файлы исполняются под Node (vitest/node:test) и легитимно используют
  // node-globals (process, Buffer, __dirname…). Браузерный набор globals из блока
  // выше их не покрывает — без этого no-undef падает на `process.cwd()` и т.п.
  // globals мерджатся с основным блоком: тесты рендерят компоненты (нужен browser)
  // и параллельно ходят в node:fs/process — поэтому добавляем node, а не заменяем.
  {
    files: ['src/**/*.{test,spec}.{js,jsx}'],
    languageOptions: {
      globals: {
        ...globals.node,
      },
    },
  },
];
