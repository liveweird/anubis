import { defineConfig } from 'vitest/config'
import react from '@vitejs/plugin-react'

// https://vite.dev/config/
export default defineConfig({
  plugins: [react()],
  server: {
    // 5182: Anubis's own port, beside the sibling stacks' 5173-5181.
    port: 5182,
    // The report app's plain connector (AppConfig.HTTP_PORT, 127.0.0.1 only); the https one is for the container.
    proxy: {
      '/api': 'http://127.0.0.1:8080',
    },
  },
  build: {
    rolldownOptions: {
      output: {
        codeSplitting: {
          groups: [
            // Groups capture their transitive deps too; keeping React (+scheduler) in its own
            // high-priority chunk stops the lazy-loaded page chunks from swallowing it
            // and importing it eagerly everywhere.
            {
              name: 'react',
              test: /node_modules[\\/](?:react|react-dom|scheduler)[\\/]/,
              priority: 10,
            },
          ],
        },
      },
    },
  },
  test: {
    globals: true,
    environment: 'happy-dom',
    setupFiles: ['./src/test/setup.ts'],
    // No CSS is processed under happy-dom: it lays nothing out, and the Mantine `env="test"` rule
    // already bypasses CSS-dependent visibility.
    // Worker threads instead of forked processes: a cheaper spawn (Hammurabi measured -6 % wall and
    // -30 % sys time on the CI-shaped 3-worker run).
    pool: 'threads',
    // One worker runs many files with NO per-file fresh worker (each isolated file paid ~275 ms of
    // worker start + the Mantine/i18n setup import). What keeps that safe: `src/test/setup.ts`
    // clears the module registry before every file (so a file's own `vi.mock`s apply), tests await
    // lazy chunks instead of assuming a warm registry, and the suite is proven green under
    // `--sequence.shuffle` (scripts/gates.sh runs it so). A new test that leaks state across files
    // fails there: fix the leak (reset it in `afterEach`), never flip this back.
    isolate: false,
    // Headroom over vitest's 5 s default for a contended run: setup.ts raises testing-library's async-util
    // timeout to 4 s (a cold lazy chunk), and a test awaits more than one of those.
    testTimeout: 10000,
    coverage: {
      provider: 'v8',
      // json-summary: machine-readable totals (coverage/coverage-summary.json) for a tool or a CI step that reads the numbers instead of the text table.
      reporter: ['text', 'html', 'json-summary'],
      include: ['src/**/*.{ts,tsx}'],
      exclude: [
        'src/api/schema.ts',
        'src/**/*.test.{ts,tsx}',
        'src/test/**',
        'src/main.tsx',
        'src/vite-env.d.ts',
        '**/*.d.ts',
      ],
      // Hammurabi's floors, inherited at the scaffold (M3-2b S9): they gate regressions without blocking unrelated work.
      // Raise as coverage improves (the run report, S10, raises them to the measured numbers), never lower.
      thresholds: {
        lines: 99,
        statements: 98,
        functions: 98,
        branches: 96,
      },
    },
  },
})
