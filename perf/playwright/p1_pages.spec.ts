// P1 일반 페이지 로딩 2초 이내: 화면마다 캐시 없는 첫 방문 1회 + 반복 10회, 반복 p95로 판정
import { test, expect, request, type Browser } from '@playwright/test';
import { writeFileSync } from 'node:fs';

const FRONT = process.env.FRONT ?? 'http://localhost:4173';
const BACK = process.env.BACK ?? 'http://localhost:8080';
const WS = process.env.WS ?? '1';
const REPEAT = 10;

// "다 그려졌다" 판단 요소 (perf-01 기준: 회의 1·분석 1에 참여, 작업 5는 산출물 0개라 다른 작업 사용)
const SCREENS = [
  { name: '워크스페이스 목록', path: '/workspaces', ready: `a[href="/workspaces/${WS}"]` },
  { name: '대시보드', path: `/workspaces/${WS}/home`, ready: '.task-kpis' },
  { name: '팀 작업 목록', path: `/workspaces/${WS}/tasks`, ready: '.task-row.task-item' },
  { name: '팀 작업 상세', path: `/workspaces/${WS}/tasks/7`, ready: 'strong:text-is("필수 산출물 제출")' },
  { name: '회의 목록', path: `/workspaces/${WS}/meetings`, ready: '.meeting-row' },
  { name: '회의 상세', path: `/workspaces/${WS}/meetings/1`, ready: 'table.avail-grid' },
  { name: '논의 정리 결과', path: `/workspaces/${WS}/slack/analysis/1`, ready: 'li.analysis-item' },
];

type Row = {
  name: string; path: string; firstMs: number; repeatMs: number[];
  p50: number; p95: number; max: number; firstDcl: number; firstLoad: number;
};

async function session(): Promise<string> {
  const api = await request.newContext();
  const res = await api.post(`${BACK}/api/perf/session`, { data: { userId: 1 } });
  expect(res.status()).toBe(200);
  const sid = (await res.json()).sessionId as string;
  await api.dispose();
  return sid;
}

async function newContext(browser: Browser, sid: string) {
  const context = await browser.newContext({ viewport: { width: 1366, height: 768 } });
  await context.addCookies([{ name: 'JSESSIONID', value: sid, domain: 'localhost', path: '/', httpOnly: true }]);
  return context;
}

const pct = (sorted: number[], p: number) => sorted[Math.min(sorted.length - 1, Math.ceil((p / 100) * sorted.length) - 1)];

test('P1 페이지 로딩', async ({ browser }) => {
  test.setTimeout(10 * 60_000);
  const sid = await session();
  const rows: Row[] = [];

  for (const s of SCREENS) {
    // 캐시 없는 첫 방문: 새 브라우저 컨텍스트
    const fresh = await newContext(browser, sid);
    const page = await fresh.newPage();
    let t0 = Date.now();
    await page.goto(FRONT + s.path);
    await page.locator(s.ready).first().waitFor({ state: 'visible', timeout: 30_000 });
    const firstMs = Date.now() - t0;
    const nav = await page.evaluate(() => {
      const n = performance.getEntriesByType('navigation')[0] as PerformanceNavigationTiming;
      return { dcl: Math.round(n.domContentLoadedEventEnd), load: Math.round(n.loadEventEnd) };
    });

    // 반복 10회 (같은 컨텍스트 → 정적 파일은 캐시됨, 데이터는 매번 새로 불러옴)
    const repeatMs: number[] = [];
    for (let i = 0; i < REPEAT; i++) {
      t0 = Date.now();
      await page.goto(FRONT + s.path);
      await page.locator(s.ready).first().waitFor({ state: 'visible', timeout: 30_000 });
      repeatMs.push(Date.now() - t0);
    }
    await fresh.close();

    const sorted = [...repeatMs].sort((a, b) => a - b);
    rows.push({ name: s.name, path: s.path, firstMs, repeatMs, p50: pct(sorted, 50), p95: pct(sorted, 95),
      max: sorted[sorted.length - 1], firstDcl: nav.dcl, firstLoad: nav.load });
    console.log(`${s.name}: 첫 방문 ${firstMs}ms, 반복 p50 ${pct(sorted, 50)}ms p95 ${pct(sorted, 95)}ms`);
  }

  writeFileSync(process.env.OUT ?? '../results/p1_pages.json', JSON.stringify(rows, null, 2));
  for (const r of rows) expect.soft(r.p95, `${r.name} p95`).toBeLessThanOrEqual(2000);
});
