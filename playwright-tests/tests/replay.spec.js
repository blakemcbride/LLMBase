// Replay, export, and total tenant deletion through the real UI
// (LLMBase-Spec.md M7 + tenant deletion): build in a FRESH tenant, export its
// build script from the Build Log screen, provision a second tenant from the
// pasted script, use the copy — then delete both tenants through the
// "Are you sure" popup, leaving the dev database exactly as found.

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

//  Log in and dismiss the LLM-setup notice a fresh tenant correctly shows.
async function loginFresh(page, company) {
  await login(page, company, 'kiss', 'password');
  await page.click('#message-ok');
}

//  Delete a tenant through the real UI ("Are you sure" popup).
async function uiDeleteTenant(page, shortName) {
  await page.click('#llmbase-nav-tenants');
  await page.waitForSelector('#tenants-grid .ag-root-wrapper');
  await page.locator('#tenants-grid .ag-row', { hasText: shortName }).first().click();
  await page.click('#tenants-delete');
  await page.waitForSelector('#yesno-modal');
  await expect(page.locator('#yesno-modal')).toContainText('PERMANENTLY delete');
  await page.click('#yesno-yes');
  await expect(page.locator('#tenants-grid')).not.toContainText(shortName, { timeout: 30000 });
}

function lettersSuffix() {
  return Date.now().toString().split('').map(d => 'abcdefghij'[Number(d)]).join('').slice(-8);
}

test.describe('replay, export, and tenant deletion', () => {

  test('build → export → provision a copy → use it → delete both tenants', async ({ page, request }) => {
    test.setTimeout(90000);   // five logins and a provisioning round-trip
    const sfx = lettersSuffix();
    const entity = 'rp' + sfx;
    const form = entity + 's';
    const label = 'Rp ' + sfx;
    const shortA = ('a' + sfx).slice(0, 10);
    const shortB = ('b' + sfx).slice(0, 10);

    //  A fresh SOURCE tenant with a three-instruction app (constant-size
    //  export, unlike demo's ever-growing history).
    const adminUuid = await apiLogin(request, 'admin');
    await api(request, adminUuid, 'services/llmbase/TenantAdmin', 'create', {
      shortName: shortA, name: 'Replay Source ' + sfx,
      firstUserName: 'kiss', firstUserPassword: 'password'
    });
    const aUuid = await apiLogin(request, shortA);
    await api(request, aUuid, 'services/llmbase/AppBuild', 'applyInstruction', {
      instruction: 'Playwright replay: a small app to export.',
      ops: [
        {op: 'define_entity', name: entity, label: label, fields: [
          {name: 'name', type: 'text', required: true}
        ]},
        {op: 'define_form', name: form, entity: entity, label: label},
        {op: 'add_nav_item', form: form}
      ]
    });

    //  Export through the source tenant's Build Log screen (a downloaded file).
    await loginFresh(page, shortA);
    await page.click('#llmbase-nav-build');
    await page.waitForSelector('#bl-grid .ag-root-wrapper');
    await expect(page.locator('#bl-grid')).toContainText('Playwright replay');
    const [download] = await Promise.all([
      page.waitForEvent('download'),
      page.click('#bl-export')
    ]);
    const script = require('fs').readFileSync(await download.path(), 'utf8');
    expect(script).toContain('"formatVersion"');
    await logout(page);

    //  Provision the copy from the pasted script (exact mode).
    await login(page, 'admin', 'kiss', 'password');
    await page.click('#llmbase-nav-tenants');
    await page.waitForSelector('#tenants-grid .ag-root-wrapper');
    await page.click('#tenants-new');
    await page.waitForSelector('#tn-short');
    await page.fill('#tn-short', shortB);
    await page.fill('#tn-name', 'Replayed ' + sfx);
    await page.fill('#tn-user', 'kiss');
    await page.fill('#tn-password', 'password');
    await page.fill('#tn-password2', 'password');
    await page.setInputFiles('#tn-script-file', {
      name: 'functionality.json',
      mimeType: 'application/json',
      buffer: Buffer.from(script)
    });
    await page.selectOption('#tn-replay-mode', 'exact');
    await page.click('#tn-ok');
    await expect(page.locator('#tenants-grid')).toContainText(shortB, { timeout: 30000 });
    await logout(page);

    //  Use the copy: its replayed nav button and form work.
    await loginFresh(page, shortB);
    const navButton = page.getByRole('button', { name: label }).first();
    await expect(navButton).toBeVisible();
    await navButton.click();
    await page.waitForSelector('#df-grid .ag-root-wrapper');
    await page.click('#df-new');
    await page.waitForSelector('#df-f-name');
    await page.fill('#df-f-name', 'Copied Record');
    await page.click('#df-ok');
    await expect(page.locator('#df-grid')).toContainText('Copied Record');
    await logout(page);

    //  TOTALLY delete both tenants through the real UI popup.
    await login(page, 'admin', 'kiss', 'password');
    await uiDeleteTenant(page, shortB);
    await uiDeleteTenant(page, shortA);
    await logout(page);

    //  A deleted tenant's login is dead.
    await page.goto('/');
    await page.waitForSelector('#company');
    await page.fill('#company', shortB);
    await page.fill('#username', 'kiss');
    await page.fill('#password', 'password');
    await page.click('#login');
    await expect(page.locator('#llmbase-nav-logout')).toHaveCount(0);
    await expect(page.locator('#company')).toBeVisible();
  });

});
