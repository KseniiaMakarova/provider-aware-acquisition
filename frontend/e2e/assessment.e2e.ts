import { expect, test } from '@playwright/test';

/** Values the browser must never receive before the provider was acquired (labels or hidden columns). */
const NEVER_SENT = ['default payment next month', 'SEX', 'EDUCATION', 'MARRIAGE', 'AGE'];

test('an assessment starts from the account list, runs to the end and survives a reload', async ({ page }, info) => {
  const bodies: string[] = [];
  page.on('response', async (response) => {
    if (response.url().includes('/api/v1/')) {
      bodies.push(await response.text().catch(() => ''));
    }
  });

  await page.goto('/accounts');
  await expect(page.getByRole('heading', { name: 'Accounts' })).toBeVisible();
  await expect(page.getByTestId('final-evaluation')).toHaveCount(0);
  await page.getByTestId('search').fill('4');
  await expect(page.getByTestId('start-4')).toBeVisible();
  await page.screenshot({ path: info.outputPath('1-accounts.png'), fullPage: true });

  await page.getByTestId('start-4').click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toContainText('Assess account 4');
  await expect(dialog).toContainText('Adaptive (provider-aware)');
  await page.waitForFunction(() => document.getAnimations().every((a) => a.playState !== 'running'));
  await page.screenshot({ path: info.outputPath('2-start-dialog.png') });
  await dialog.getByTestId('start').click();

  await expect(page).toHaveURL(/\/assessments\/[0-9a-f-]{36}$/);
  await expect(page.getByTestId('status')).toHaveText('In progress');
  await expect(page.getByTestId('group-REPAYMENT_HISTORY')).toContainText('not acquired');

  await page.getByTestId('next').click();
  await expect(page.getByTestId('timeline')).toContainText('was requested');
  await page.getByTestId('run').click();
  await expect(page.getByTestId('status')).toHaveText('Finished');
  await expect(page.getByTestId('timeline')).toContainText('Stopped:');
  const probability = await page.getByTestId('probability').textContent();
  await page.screenshot({ path: info.outputPath('3-assessment.png'), fullPage: true });

  await page.getByText('Technical details').click();
  await expect(page.getByTestId('decision')).toBeVisible();
  await page.screenshot({ path: info.outputPath('4-technical-details.png'), fullPage: true });

  await page.reload();
  await expect(page.getByTestId('status')).toHaveText('Finished');
  await expect(page.getByTestId('probability')).toHaveText(probability ?? '');

  for (const body of bodies) {
    for (const hidden of NEVER_SENT) {
      expect(body, `a response contains ${hidden}`).not.toContain(`"${hidden}"`);
    }
  }
});

test('the assessments list filters by account and reopens a stored assessment', async ({ page }) => {
  await page.goto('/assessments');
  await expect(page.getByRole('heading', { name: 'Assessments' })).toBeVisible();
  await page.getByTestId('filter-account').fill('4');
  await expect(page.locator('tr.mat-mdc-row').first()).toContainText('Neutral providers');
  const first = page.locator('[data-testid^="open-"]').first();
  await expect(first).toBeVisible();
  await first.click();
  await expect(page).toHaveURL(/\/assessments\/[0-9a-f-]{36}$/);
  await expect(page.getByTestId('probability')).toBeVisible();
});
