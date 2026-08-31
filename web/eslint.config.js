import js from '@eslint/js'
import globals from 'globals'
import tseslint from 'typescript-eslint'
import reactHooks from 'eslint-plugin-react-hooks'

/**
 * Lint rules chosen for what they catch here, not for a house style.
 *
 * The type checker already covers most of what a linter used to. What it does not cover is
 * the rules of hooks — and calling a hook inside an array literal, which is legal TypeScript
 * and a latent bug, is a mistake this codebase actually made.
 */
export default tseslint.config(
  { ignores: ['dist', 'src/api/gen', 'playwright-report', 'test-results'] },
  js.configs.recommended,
  ...tseslint.configs.recommendedTypeChecked,
  {
    files: ['**/*.{ts,tsx}'],
    languageOptions: {
      globals: { ...globals.browser, ...globals.node },
      parserOptions: { projectService: true, tsconfigRootDir: import.meta.dirname },
    },
    plugins: { 'react-hooks': reactHooks },
    rules: {
      ...reactHooks.configs.recommended.rules,

      // A floating promise in a click handler is a request nobody is waiting on and whose
      // failure nobody sees. `void` at the call site says the omission was deliberate.
      '@typescript-eslint/no-floating-promises': 'error',
      '@typescript-eslint/no-misused-promises': [
        'error',
        { checksVoidReturn: { attributes: false } },
      ],

      // Generated protobuf types are precise; casting past them defeats the point of
      // generating them. Warn rather than error: a few casts at the boundary are honest.
      '@typescript-eslint/no-unsafe-assignment': 'warn',
      '@typescript-eslint/no-unsafe-member-access': 'warn',
      '@typescript-eslint/no-unsafe-argument': 'warn',
      '@typescript-eslint/no-unsafe-call': 'warn',
      '@typescript-eslint/no-unsafe-return': 'warn',

      '@typescript-eslint/no-unused-vars': ['error', { argsIgnorePattern: '^_' }],
      // Deliberate: catch blocks here swallow on purpose and say why in a comment.
      'no-empty': ['error', { allowEmptyCatch: true }],
    },
  },
  {
    // Tests reach into internals and assert on shapes the type checker cannot know.
    files: ['**/*.test.ts', '**/*.test.tsx', 'e2e/**'],
    rules: {
      '@typescript-eslint/no-unsafe-assignment': 'off',
      '@typescript-eslint/no-unsafe-member-access': 'off',
      '@typescript-eslint/no-non-null-assertion': 'off',
    },
  },
)
