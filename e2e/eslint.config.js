import js from '@eslint/js'
import globals from 'globals'
import sonarjs from 'eslint-plugin-sonarjs'
import tseslint from 'typescript-eslint'
import { defineConfig, globalIgnores } from 'eslint/config'

// The e2e workspace's quality gate, the sibling of web/eslint.config.js: zero findings, no baseline, one commented override per
// deliberate idiom, and no inline suppression comment (Anubis's own conventions.v1 counts them).
export default defineConfig([
  globalIgnores(['node_modules', 'playwright-report', 'test-results', '.playwright', '.stack', 'stack-logs']),
  {
    files: ['**/*.ts', '**/*.mjs'],
    extends: [js.configs.recommended, tseslint.configs.recommended, sonarjs.configs.recommended],
    languageOptions: {
      globals: globals.node,
    },
    rules: {
      '@typescript-eslint/no-unused-vars': [
        'error',
        { argsIgnorePattern: '^_', varsIgnorePattern: '^_', caughtErrorsIgnorePattern: '^_' },
      ],
      // The suite drives a stack it starts itself on loopback; its https connector's certificate is a throwaway one.
      'sonarjs/no-clear-text-protocols': 'off',
      // The suite drives the repo's own toolchain by name (docker, keytool, mise) in its global setup, as the gates script does.
      'sonarjs/no-os-command-from-path': 'off',
      // Test titles are literal sentences mirrored verbatim by the scenario files (scenarios/README.md).
      'sonarjs/parameterized-tests': 'off',
      // The one account's password is read from the stack's own throwaway file; a fixture such as 'definitely-wrong' is no secret.
      'sonarjs/no-hardcoded-passwords': 'off',
      // A journey test is one long function by design (numbered user steps); backstops only.
      'sonarjs/cognitive-complexity': ['error', 25],
      complexity: ['error', 30],
      'max-lines-per-function': ['error', { max: 250, skipBlankLines: true, skipComments: true }],
      'max-depth': ['error', 5],
      'max-params': ['error', 6],
    },
  },
])
