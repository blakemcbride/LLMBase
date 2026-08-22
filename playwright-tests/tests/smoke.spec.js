// Kernel smoke suite: login, dashboard system status, and permission-based UI
// gating, driven through the real screens against the dev servers.

const { test, expect } = require('@playwright/test');
const { login, logout } = require('./helpers');

test.describe('login', () => {

  test('bad company is rejected', async ({ page }) => {
    await page.goto('/');
    await page.waitForSelector('#company');
    await page.fill('#company', 'nosuch');
    await page.fill('#username', 'kiss');
    await page.fill('#password', 'password');
    await page.click('#login');
    //  Stays on the login screen (password cleared, no shell).
    await expect(page.locator('#llmbase-nav-dashboard')).toHaveCount(0);
    await expect(page.locator('#company')).toBeVisible();
  });

  test('demo tenant login reaches the dashboard', async ({ page }) => {
    await login(page, 'demo', 'kiss', 'password');
    await page.click('#llmbase-nav-dashboard');
    //  Live system status from the backend: version, both LLMs, database, time.
    await expect(page.locator('#hs-db')).toHaveText('PostgreSQL');
    await expect(page.locator('#hs-llm')).toContainText(/mock|ollama|openai|anthropic|openrouter/);
    await expect(page.locator('#hs-embeddings')).toContainText(/mock|ollama|openai/);
    await expect(page.locator('#hs-version')).not.toBeEmpty();
  });

});

test.describe('permission-based UI gating', () => {

  test('admin tenant sees Tenants; demo tenant does not', async ({ page }) => {
    await login(page, 'admin', 'kiss', 'password');
    await expect(page.locator('#llmbase-nav-tenants')).toBeVisible();
    await expect(page.locator('#llmbase-nav-users')).toBeVisible();
    //  The admin tenant administers tenants and its own users ONLY — the shell hides
    //  every business screen for it, Audit included.
    await expect(page.locator('#llmbase-nav-audit')).toBeHidden();

    //  Tenants screen lists both dev tenants with schema versions.
    await page.click('#llmbase-nav-tenants');
    await page.waitForSelector('#tenants-grid');
    await expect(page.locator('#tenants-grid')).toContainText('demo');
    await expect(page.locator('#tenants-grid')).toContainText('admin');

    await logout(page);
    await login(page, 'demo', 'kiss', 'password');
    await expect(page.locator('#llmbase-nav-users')).toBeVisible();
    await expect(page.locator('#llmbase-nav-tenants')).toBeHidden();
  });

  test('a readonly user sees no admin nav', async ({ page }) => {
    //  Ensure the readonly user exists (created through the real Users screen).
    await login(page, 'demo', 'kiss', 'password');
    await page.click('#llmbase-nav-users');
    await page.waitForSelector('#users-grid .ag-root-wrapper');
    //  Rows load asynchronously; 'kiss' is always present, so its appearance
    //  means the grid is populated and the 'uiviewer' check below is meaningful.
    await expect(page.locator('#users-grid')).toContainText('kiss');
    const exists = await page.locator('#users-grid').textContent().then(t => t.includes('uiviewer'));
    if (!exists) {
      await page.click('#users-new');
      await page.waitForSelector('#ue-username');
      await page.fill('#ue-username', 'uiviewer');
      await page.fill('#ue-password', 'uiviewer1');
      await page.fill('#ue-password2', 'uiviewer1');
      await page.selectOption('#ue-role', 'readonly');
      await page.click('#ue-ok');
      await expect(page.locator('#users-grid')).toContainText('uiviewer');
    }
    await logout(page);

    //  The readonly user: no admin nav, but chat and memories are available.
    await login(page, 'demo', 'uiviewer', 'uiviewer1');
    await expect(page.locator('#llmbase-nav-users')).toBeHidden();
    await expect(page.locator('#llmbase-nav-audit')).toBeHidden();
    await expect(page.locator('#llmbase-nav-tenants')).toBeHidden();
    await expect(page.locator('#llmbase-nav-observability')).toBeHidden();
    await expect(page.locator('#llmbase-nav-chat')).toBeVisible();
    await expect(page.locator('#llmbase-nav-memories')).toBeVisible();
  });

  test('an admin sees observability and it renders live counters', async ({ page }) => {
    await login(page, 'demo', 'kiss', 'password');
    await expect(page.locator('#llmbase-nav-observability')).toBeVisible();
    await page.click('#llmbase-nav-observability');
    await page.waitForSelector('#obs-llm-grid .ag-root-wrapper');
    //  The login/shell traffic itself produces counted activity.
    await expect(page.locator('#obs-summary')).toContainText('Retrieval searches');
  });

});
