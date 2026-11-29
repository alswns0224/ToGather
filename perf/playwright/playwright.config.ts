import { defineConfig } from '@playwright/test';

export default defineConfig({
  testDir: '.',
  testMatch: 'p1_*.spec.ts',
  workers: 1,
  reporter: [['list'], ['json', { outputFile: '../results/p1_playwright_report.json' }]],
  use: { browserName: 'chromium', headless: true },
});
