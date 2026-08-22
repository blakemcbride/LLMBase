// The Memories screen: what the agent remembers, managed through the real UI.

const { test, expect } = require('@playwright/test');
const { login } = require('./helpers');

test.describe('memories screen', () => {

  test('add, edit, and forget a memory', async ({ page }) => {
    const key = 'pw pref ' + Date.now();

    await login(page, 'demo', 'kiss', 'password');
    await page.click('#llmbase-nav-memories');
    await page.waitForSelector('#memories-grid .ag-root-wrapper');

    //  Add ("Just for me" is the default scope).
    await page.click('#memories-new');
    await page.waitForSelector('#me-key');
    await page.fill('#me-key', key);
    await page.fill('#me-value', 'green');
    await page.click('#me-ok');
    await expect(page.locator('#memories-grid')).toContainText(key);
    await expect(page.locator('#memories-grid')).toContainText('green');

    //  Edit the value.
    await page.locator('#memories-grid .ag-row', { hasText: key }).first().click();
    await page.click('#memories-edit');
    await page.waitForSelector('#me-value');
    await page.fill('#me-value', 'purple');
    await page.click('#me-ok');
    await expect(page.locator('#memories-grid')).toContainText('purple');

    //  Forget it (confirmation dialog).
    await page.locator('#memories-grid .ag-row', { hasText: key }).first().click();
    await page.click('#memories-delete');
    await page.waitForSelector('#yesno-modal');
    await page.click('#yesno-yes');
    await expect(page.locator('#memories-grid')).not.toContainText(key);
  });

});
