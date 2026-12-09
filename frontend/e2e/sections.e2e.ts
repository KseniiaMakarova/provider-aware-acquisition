import { expect, test } from '@playwright/test';

test('the overview shows the served data and the loaded versions', async ({ page }, info) => {
  await page.goto('/');
  await expect(page).toHaveURL(/\/overview$/);
  await expect(page.getByTestId('served-data')).toContainText('Validation data');
  await expect(page.getByTestId('versions')).toContainText('Available');
  await expect(page.getByTestId('versions')).toContainText('mask-hgb-');
  await page.screenshot({ path: info.outputPath('overview.png'), fullPage: true });
});

test('the strategies page explains every preset', async ({ page }, info) => {
  await page.goto('/strategies');
  await expect(page.getByTestId('strategy-ADAPTIVE')).toContainText('worth its price');
  await expect(page.getByTestId('strategy-REPAYMENT_FIRST')).toContainText('At most 1 provider call');
  await page.screenshot({ path: info.outputPath('strategies.png'), fullPage: true });
});

test('a scenario is duplicated, changed, used in the start dialog and deleted', async ({ page }, info) => {
  const name = `Expensive billing ${Date.now()}`;

  await page.goto('/scenarios');
  await page.getByTestId('open-default-v1').click();
  await expect(page.getByTestId('kind')).toHaveText('Preset');
  await expect(page.getByTestId('delete')).toHaveCount(0);
  await page.getByTestId('duplicate').click();

  await expect(page).toHaveURL(/\/scenarios\/new\?from=default-v1$/);
  await page.getByTestId('name').fill(name);
  await page.getByTestId('provider-BILLING_HISTORY').getByTestId('cost').fill('4');
  await page.screenshot({ path: info.outputPath('scenario-form.png'), fullPage: true });
  await page.getByTestId('save').click();

  await expect(page).toHaveURL(/\/scenarios\/custom-/);
  await expect(page.getByRole('heading', { name })).toBeVisible();
  await expect(page.getByTestId('kind')).toHaveText('Custom');
  await expect(page.getByTestId('providers')).toContainText('Billing history');
  const id = page.url().split('/').pop()!;
  await page.screenshot({ path: info.outputPath('scenario.png'), fullPage: true });

  // The new scenario can be chosen for an assessment right away.
  await page.goto('/accounts');
  await page.getByTestId('start-4').click();
  await page.getByTestId('scenario').click();
  await expect(page.getByRole('option', { name })).toBeVisible();
  await page.keyboard.press('Escape');
  await page.keyboard.press('Escape');

  await page.goto(`/scenarios/${id}`);
  await page.getByTestId('delete').click();
  await expect(page.getByRole('dialog')).toContainText('kept unchanged');
  await page.getByTestId('confirm-delete').click();
  await expect(page).toHaveURL(/\/scenarios$/);
  await expect(page.getByText(name)).toHaveCount(0);

  // A deleted scenario stays readable by its ID, marked as deleted.
  await page.goto(`/scenarios/${id}`);
  await expect(page.getByTestId('deleted')).toBeVisible();
});
