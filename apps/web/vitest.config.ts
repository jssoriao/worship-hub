import { defineConfig } from 'vitest/config'

export default defineConfig({
  test: {
    include: ['test/**/*.test.ts', 'src/**/*.test.ts'],
    // one migrated database for the whole run; every test starts from a copy of it (test/helpers.ts)
    globalSetup: ['test/global-setup.ts'],
    testTimeout: 30_000,
    // a busy machine (or CI runner) can take a while to start the first database of a file
    hookTimeout: 30_000,
  },
})
