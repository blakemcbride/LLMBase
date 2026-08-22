// Functionality transfer without data, through the real UI: tenant A builds an
// app and enters records; the administrator gives A's functionality to
// EXISTING tenant B via Tenants → Import Script; B has the whole app, empty.
// Both tenants are deleted at the end.

const { test, expect } = require('@playwright/test');
const { login, logout } = require('./helpers');

const BACKEND = 'http://localhost:8101/rest';

async function api(request, uuid, klass, method, data) {
  const res = await request.post(BACKEND, {
    data: Object.assign({_uuid: uuid, _method: method, _class: klass, _package: ''}, data)
  });
  const json = await res.json();
  expect(json._Success, klass + '.' + method + ': ' + (json._ErrorMessage || '')).toBe(true);
  return json;
}

async function apiLogin(request, company) {
  const res = await request.post(BACKEND, {
    data: {_uuid: '', _method: 'Login', _class: '', _package: '',
           company: company, username: 'kiss', password: 'password'}
  });
  const json = await res.json();
  expect(json._Success, 'login to ' + company).toBe(true);
  return json.uuid;
}

function lettersSuffix() {
  return Date.now().toString().split('').map(d => 'abcdefghij'[Number(d)]).join('').slice(-8);
}

test.describe('functionality transfer', () => {

  test("one tenant's app moves to another with none of its data", async ({ page, request }) => {
    test.setTimeout(90000);
    const sfx = lettersSuffix();
    const entity = 'tx' + sfx;
    const form = entity + 's';
    const label = 'Tx ' + sfx;
    const shortA = ('s' + sfx).slice(0, 10);
    const shortB = ('t' + sfx).slice(0, 10);

    //  Tenant A: an app AND data (a record with an encrypted field).
    const adminUuid = await apiLogin(request, 'admin');
    await api(request, adminUuid, 'services/llmbase/TenantAdmin', 'create', {
      shortName: shortA, name: 'Xfer Source ' + sfx,
      firstUserName: 'kiss', firstUserPassword: 'password'});
    await api(request, adminUuid, 'services/llmbase/TenantAdmin', 'create', {
      shortName: shortB, name: 'Xfer Target ' + sfx,
      firstUserName: 'kiss', firstUserPassword: 'password'});
    const aUuid = await apiLogin(request, shortA);
    await api(request, aUuid, 'services/llmbase/AppBuild', 'applyInstruction', {
      instruction: 'Transfer probe app.',
      ops: [
        {op: 'define_entity', name: entity, label: label, fields: [
          {name: 'name', type: 'text', required: true},
          {name: 'secret', type: 'text', encrypted: true}
        ]},
        {op: 'define_form', name: form, entity: entity, label: label},
        {op: 'add_nav_item', form: form}
      ]});
    await api(request, aUuid, 'services/llmbase/AppData', 'save', {
      entity: entity, values: {name: 'Source Private Record', secret: 'DO-NOT-SHARE'}});

    try {
      //  The administrator pulls A's functionality straight from the Tenants
      //  screen — Export Tenant downloads a FILE (no need to log into A)...
      await login(page, 'admin', 'kiss', 'password');
      await page.click('#llmbase-nav-tenants');
      await page.waitForSelector('#tenants-grid .ag-root-wrapper');
      await page.locator('#tenants-grid .ag-row', { hasText: shortA }).first().click();
      const [download] = await Promise.all([
        page.waitForEvent('download'),
        page.click('#tenants-export')
      ]);
      expect(download.suggestedFilename()).toBe(shortA + '-functionality.json');
      const scriptText = require('fs').readFileSync(await download.path(), 'utf8');
      //  The file provably carries no data.
      expect(scriptText).toContain(entity);
      expect(scriptText).not.toContain('Source Private Record');
      expect(scriptText).not.toContain('DO-NOT-SHARE');

      //  ...and gives it to EXISTING tenant B by SELECTING the file
      //  (Import Script).
      await page.locator('#tenants-grid .ag-row', { hasText: shortB }).first().click();
      await page.click('#tenants-import');
      await page.waitForSelector('#ti-script-file');
      await page.setInputFiles('#ti-script-file', {
        name: shortA + '-functionality.json',
        mimeType: 'application/json',
        buffer: Buffer.from(scriptText)
      });
      await page.selectOption('#ti-replay-mode', 'exact');
      await page.click('#ti-ok');
      await expect(page.locator('#msg-modal')).toContainText('instruction(s) applied',
          { timeout: 30000 });
      await page.click('#message-ok');
      await logout(page);

      //  Tenant B has the whole app — EMPTY — and it works.
      await login(page, shortB, 'kiss', 'password');
      await page.click('#message-ok');   // fresh tenant: LLM not configured yet
      const navButton = page.getByRole('button', { name: label }).first();
      await expect(navButton).toBeVisible();
      await navButton.click();
      await page.waitForSelector('#df-grid .ag-root-wrapper');
      await expect(page.locator('#df-grid')).not.toContainText('Source Private Record');
      await page.click('#df-new');
      await page.waitForSelector('#df-f-name');
      await page.fill('#df-f-name', 'Target Own Record');
      await page.fill('#df-f-secret', 'target-secret');
      await page.click('#df-ok');
      await expect(page.locator('#df-grid')).toContainText('Target Own Record');
      await logout(page);
    } finally {
      //  Both probe tenants vanish.
      const cleanupUuid = await apiLogin(request, 'admin');
      for (const short of [shortA, shortB]) {
        const list = await api(request, cleanupUuid, 'services/llmbase/TenantAdmin', 'list', {});
        const row = (list.rows || []).find(r => r.shortName === short);
        if (row)
          await api(request, cleanupUuid, 'services/llmbase/TenantAdmin', 'delete',
              {tenantId: row.tenantId});
      }
    }
  });

});
