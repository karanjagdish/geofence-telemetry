import AxeBuilder from '@axe-core/playwright';
import { expect, test } from '@playwright/test';
import type { Page } from '@playwright/test';

const OP1_USER = process.env.E2E_OP1_USER ?? 'op01';
const OP1_PASS = process.env.E2E_OP1_PASS ?? 'test-operator-password';
const SUP_USER = process.env.E2E_SUP_USER ?? 'sup01';
const SUP_PASS = process.env.E2E_SUP_PASS ?? 'test-supervisor-password';

async function signIn(page: Page, username: string, password: string): Promise<void> {
  await page.goto('/');
  await page.getByLabel('Username').fill(username);
  await page.getByLabel('Password').fill(password);
  await page.getByRole('button', { name: 'Sign In' }).click();
  await expect(page.getByTestId('connection-status')).toBeVisible();
  await expect(page.getByTestId('user-badge')).toContainText(username);
}

test.describe('Geofence Telemetry Console E2E', () => {
  test('1. Login and initial load of zones and live assets on canvas', async ({ page }) => {
    await signIn(page, OP1_USER, OP1_PASS);

    await expect(page.getByTestId('connection-status')).toHaveText(/Live/);
    await expect(page.getByText(/Zones \(12\)/)).toBeVisible();

    const canvas = page.locator('canvas');
    await expect(canvas).toBeVisible();
    const box = await canvas.boundingBox();
    expect(box).not.toBeNull();
    expect(box!.width).toBeGreaterThan(200);
    expect(box!.height).toBeGreaterThan(200);

    await expect
      .poll(async () => {
        const text = await page.getByTestId('visible-asset-count').textContent();
        const match = text?.match(/\d+/);
        return match ? Number(match[0]) : 0;
      })
      .toBeGreaterThan(0);

    // Sign out and verify supervisor sign-in
    await page.getByRole('button', { name: 'Sign Out' }).click();
    await expect(page.getByRole('heading', { name: 'Operator Sign In' })).toBeVisible();

    await signIn(page, SUP_USER, SUP_PASS);
    await expect(page.getByTestId('user-badge')).toContainText('SUPERVISOR');
  });

  test('2. Alert workflow (claim -> release -> claim -> resolve) and two-context 409 conflict recovery', async ({
    browser,
  }) => {
    const contextA = await browser.newContext();
    const contextB = await browser.newContext();
    const pageA = await contextA.newPage();
    const pageB = await contextB.newPage();

    try {
      await signIn(pageA, OP1_USER, OP1_PASS);
      await signIn(pageB, SUP_USER, SUP_PASS);

      const openCardA = pageA
        .locator('[data-testid^="alert-card-"]')
        .filter({ has: pageA.getByRole('button', { name: 'Claim', exact: true }) })
        .first();
      await expect(openCardA).toBeVisible();
      const cardTestId = await openCardA.getAttribute('data-testid');
      expect(cardTestId).toBeTruthy();

      const cardA = pageA.getByTestId(cardTestId!);
      const cardB = pageB.getByTestId(cardTestId!);

      // Pause SSE & background alert refetches on pageA so pageA keeps the stale Claim button
      await pageA.route('**/api/v1/live/events', (route) => route.abort('aborted'));
      await pageA.route('**/api/v1/alerts*', (route) => route.abort('aborted'));

      // Context B claims the alert first
      await cardB.getByRole('button', { name: 'Claim', exact: true }).click();
      await expect(cardB).toContainText('CLAIMED');
      await expect(cardB).toContainText(SUP_USER);

      // Re-enable alerts refetch on pageA before triggering the stale Claim so 409 invalidation updates UI
      await pageA.unroute('**/api/v1/alerts*');
      await pageA.unroute('**/api/v1/live/events');

      // Context A tries to claim the already-claimed alert -> 409 ALERT_ALREADY_CLAIMED
      await cardA.getByRole('button', { name: 'Claim', exact: true }).click();

      const conflictBanner = pageA.getByTestId('alert-conflict-banner');
      await expect(conflictBanner).toBeVisible();
      await expect(conflictBanner).toContainText('ALERT_ALREADY_CLAIMED');
      await expect(cardA).toContainText('CLAIMED');
      await expect(cardA).toContainText(SUP_USER);

      // Supervisor (Context B) releases the alert back to OPEN
      await cardB.getByRole('button', { name: 'Release', exact: true }).click();
      await expect(cardB).toContainText('OPEN');
      await expect(cardA.getByRole('button', { name: 'Claim', exact: true })).toBeVisible();

      // Single-user workflow on Context A: claim -> release -> claim -> resolve with note
      await cardA.getByRole('button', { name: 'Claim', exact: true }).click();
      await expect(cardA).toContainText('CLAIMED');

      await cardA.getByRole('button', { name: 'Release', exact: true }).click();
      await expect(cardA).toContainText('OPEN');

      await cardA.getByRole('button', { name: 'Claim', exact: true }).click();
      await expect(cardA).toContainText('CLAIMED');

      await cardA.getByRole('button', { name: 'Resolve', exact: true }).click();
      await cardA
        .getByLabel('Resolution note (1–500 chars)')
        .fill('Verified transit clearance via E2E check');
      await cardA.getByRole('button', { name: 'Confirm Resolve' }).click();

      await expect(cardA).toContainText('RESOLVED');
      await expect(cardA).toContainText('Verified transit clearance via E2E check');
    } finally {
      await contextA.close();
      await contextB.close();
    }
  });

  test('3. Live SSE resilience: drop and restore /api/v1/live/events without page reload', async ({
    page,
  }) => {
    await signIn(page, OP1_USER, OP1_PASS);
    await expect(page.getByTestId('connection-status')).toHaveText(/Live/);

    // Simulate outage / dropped stream
    await page.context().setOffline(true);
    await expect(page.getByTestId('connection-status')).toHaveText(/Reconnecting/, {
      timeout: 15_000,
    });

    // Restore connectivity without reloading page
    await page.context().setOffline(false);
    await expect(page.getByTestId('connection-status')).toHaveText(/Live/, {
      timeout: 15_000,
    });
  });

  test('4. Strict air-gap audit: zero external network requests', async ({ page }) => {
    const externalRequests: string[] = [];

    page.on('request', (request) => {
      const url = request.url();
      if (url.startsWith('data:') || url.startsWith('blob:')) {
        return;
      }
      const parsed = new URL(url);
      const isLocalHost =
        parsed.hostname === 'localhost' ||
        parsed.hostname === '127.0.0.1' ||
        parsed.hostname === '::1';
      if (!isLocalHost) {
        externalRequests.push(url);
      }
    });

    await signIn(page, OP1_USER, OP1_PASS);
    await page.getByRole('tab', { name: 'Zone Occupancy' }).click();
    await expect(page.getByTestId('zone-occupancy-view')).toBeVisible();
    await page.getByRole('tab', { name: 'Tactical Map' }).click();

    expect(externalRequests).toEqual([]);
  });

  test('5. Performance & cleanliness: zero console errors, zero pageerrors, long tasks < 200ms', async ({
    page,
  }) => {
    // E2E_OBSERVE_MS keeps the console open under live load (e.g. during replay.py --speed 5)
    // before the long-task budget is checked; 0 runs the short interaction-only check.
    const observeMs = Number(process.env.E2E_OBSERVE_MS ?? 0);
    test.setTimeout(45_000 + observeMs);
    const pageErrors: string[] = [];
    const consoleErrors: string[] = [];

    page.on('pageerror', (err) => pageErrors.push(err.message));
    page.on('console', (msg) => {
      if (msg.type() === 'error') {
        consoleErrors.push(msg.text());
      }
    });

    await page.addInitScript(() => {
      const longTasks: number[] = [];
      (window as unknown as { __longTasks: number[] }).__longTasks = longTasks;
      if (typeof PerformanceObserver !== 'undefined') {
        try {
          const observer = new PerformanceObserver((list) => {
            for (const entry of list.getEntries()) {
              longTasks.push(entry.duration);
            }
          });
          observer.observe({ type: 'longtask', buffered: true });
        } catch {
          // Ignore if longtask entry type is unavailable.
        }
      }
    });

    await signIn(page, OP1_USER, OP1_PASS);

    // Exercise map pan/zoom & alert focus
    await page.getByRole('button', { name: 'Zoom in' }).click();
    await page.getByRole('button', { name: 'Pan map east' }).click();
    await page.getByRole('button', { name: 'Reset map view to Pacific sector' }).click();

    const firstAlertFocusBtn = page
      .locator('[data-testid^="alert-card-"] button[aria-label^="Focus asset"]')
      .first();
    if ((await firstAlertFocusBtn.count()) > 0) {
      await firstAlertFocusBtn.click();
      await expect(page.getByTestId('asset-drawer')).toBeVisible();
      await page.getByRole('button', { name: 'Show Track History' }).click();
      await expect(page.getByText(/Track polyline:/)).toBeVisible();
    }

    if (observeMs > 0) {
      await page.waitForTimeout(observeMs);
    }

    const longTasks = await page.evaluate(
      () => (window as unknown as { __longTasks?: number[] }).__longTasks ?? [],
    );
    const overBudget = longTasks.filter((duration) => duration >= 200);
    test.info().annotations.push({
      type: 'long-tasks',
      description: `observed ${observeMs} ms: ${longTasks.length} long tasks, max ${Math.round(Math.max(0, ...longTasks))} ms`,
    });

    expect(pageErrors).toEqual([]);
    expect(consoleErrors).toEqual([]);
    expect(overBudget).toEqual([]);
  });

  test('6. Accessibility: WCAG 2.1 AA axe-core audit across login, alert queue, and zone occupancy table', async ({
    page,
  }) => {
    await page.goto('/');
    await expect(page.getByRole('heading', { name: 'Operator Sign In' })).toBeVisible();

    const loginResults = await new AxeBuilder({ page })
      .withTags(['wcag2a', 'wcag2aa'])
      .analyze();
    expect(
      loginResults.violations.filter(
        (v) => v.impact === 'critical' || v.impact === 'serious',
      ),
    ).toEqual([]);

    await signIn(page, OP1_USER, OP1_PASS);

    const mapAndAlertsResults = await new AxeBuilder({ page })
      .withTags(['wcag2a', 'wcag2aa'])
      .analyze();
    expect(
      mapAndAlertsResults.violations.filter(
        (v) => v.impact === 'critical' || v.impact === 'serious',
      ),
    ).toEqual([]);

    await page.getByRole('tab', { name: 'Zone Occupancy' }).click();
    await expect(page.getByTestId('zone-occupancy-view')).toBeVisible();

    const tableResults = await new AxeBuilder({ page })
      .withTags(['wcag2a', 'wcag2aa'])
      .analyze();
    expect(
      tableResults.violations.filter(
        (v) => v.impact === 'critical' || v.impact === 'serious',
      ),
    ).toEqual([]);
  });
});
