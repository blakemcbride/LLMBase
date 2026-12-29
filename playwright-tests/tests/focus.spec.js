// Default focus: opening a screen or a data-entry window puts the cursor in its
// first control, so typing starts immediately with no click.  Screens that are
// pure grids have nothing to focus and are not covered here.

const { test, expect } = require('@playwright/test');
const { login, serverIdle } = require('./helpers');

const BACKEND = 'http://localhost:8101/rest';

async function api(request, uuid, klass, method, data) {
  const res = await request.post(BACKEND, {
    data: Object.assign({_uuid: uuid, _method: method, _class: klass, _package: ''}, data)
  });
  const json = await res.json();
  expect(json._Success, klass + '.' + method + ': ' + (json._ErrorMessage || '')).toBe(true);
  return json;
}

async function apiLogin(request) {
  const res = await request.post(BACKEND, {
    data: {_uuid: '', _method: 'Login', _class: '', _package: '',
           company: 'demo', username: 'kiss', password: 'password'}
  });
  const json = await res.json();
  expect(json._Success).toBe(true);
  return json.uuid;
}

//  The id of whatever currently has the keyboard.
function focused(page) {
  return page.evaluate(() => document.activeElement && document.activeElement.id);
}

test.describe('default focus', () => {

  test('the login screen starts in the company field', async ({ page }) => {
    await page.goto('http://localhost:8100/index.html');
    await page.waitForSelector('#company');
    await expect.poll(() => focused(page)).toBe('company');
  });

  test('kernel entry screens open on their first control', async ({ page }) => {
    await login(page, 'demo', 'kiss', 'password');

    await page.click('#llmbase-nav-password');
    await page.waitForSelector('#cp-current');
    await expect.poll(() => focused(page)).toBe('cp-current');

    await page.click('#llmbase-nav-audit');
    await page.waitForSelector('#audit-actor');
    await expect.poll(() => focused(page)).toBe('audit-actor');

    await page.click('#llmbase-nav-llm');
    await page.waitForSelector('#lls-provider');
    await expect.poll(() => focused(page)).toBe('lls-provider');

    await page.click('#llmbase-nav-chat');
    await page.waitForSelector('#chat-input');
    await expect.poll(() => focused(page)).toBe('chat-input');
  });

  test('a window whose first control is a file chooser focuses it', async ({ page }) => {
    await login(page, 'demo', 'kiss', 'password');
    await page.click('#llmbase-nav-build');
    await page.waitForSelector('#bl-grid .ag-root-wrapper');
    await serverIdle(page);
    await page.click('#bl-import');
    await page.waitForSelector('#bl-import-file');
    await expect.poll(() => focused(page)).toBe('bl-import-file');
  });

  test('the new-tenant window opens on its first field', async ({ page }) => {
    await login(page, 'admin', 'kiss', 'password');
    await page.click('#llmbase-nav-tenants');
    await page.waitForSelector('#tenants-grid .ag-root-wrapper');
    await serverIdle(page);
    await page.click('#tenants-new');
    await page.waitForSelector('#tn-short');
    await expect.poll(() => focused(page)).toBe('tn-short');
  });

  test('a built screen and its editor open on their first control', async ({ page, request }) => {
    const suffix = Date.now().toString(36);
    const parent = 'pwfp' + suffix;
    const child = 'pwfc' + suffix;
    const parentForm = parent + '_form';
    const childForm = child + '_form';
    const parentLabel = 'FocusParent ' + suffix;
    const childLabel = 'FocusChild ' + suffix;

    const uuid = await apiLogin(request);
    await api(request, uuid, 'services/llmbase/AppBuild', 'applyInstruction', {
      instruction: 'Playwright: default-focus fixtures.',
      ops: [
        {op: 'define_entity', name: parent, label: parentLabel, fields: [
          {name: 'parent_name', type: 'text', required: true}
        ]},
        {op: 'define_entity', name: child, label: childLabel, fields: [
          {name: 'child_name', type: 'text', required: true},
          {name: 'owner', type: 'reference', entity: parent, label: 'Owner'}
        ]},
        {op: 'define_form', name: parentForm, entity: parent, label: parentLabel},
        {op: 'define_form', name: childForm, entity: child, label: childLabel,
         scope_field: 'owner'},
        {op: 'add_nav_item', form: parentForm},
        {op: 'add_nav_item', form: childForm}
      ]
    });

    try {
      await login(page, 'demo', 'kiss', 'password');

      //  A plain list screen starts in its search box; its editor starts in the
      //  first field.
      await page.getByRole('button', { name: parentLabel }).click();
      await page.waitForSelector('#df-grid .ag-root-wrapper');
      await expect.poll(() => focused(page)).toBe('df-search');
      await page.click('#df-new');
      await page.waitForSelector('#df-f-parent_name');
      await expect.poll(() => focused(page)).toBe('df-f-parent_name');
      await page.fill('#df-f-parent_name', 'Owner ' + suffix);
      await page.click('#df-ok');

      //  A scoped screen starts in its parent selector — the control that has to
      //  be used before anything else works.
      await page.getByRole('button', { name: childLabel }).click();
      await page.waitForSelector('#df-grid .ag-root-wrapper');
      await expect.poll(() => focused(page)).toBe('df-scope');

      //  Its editor skips the parent (implied by the selection) and starts in the
      //  first field the user actually fills in.
      await page.selectOption('#df-scope', { label: 'Owner ' + suffix });
      await page.click('#df-new');
      await page.waitForSelector('#df-f-child_name');
      await expect.poll(() => focused(page)).toBe('df-f-child_name');
      await page.click('#df-cancel');
    } finally {
      await api(request, uuid, 'services/llmbase/AppBuild', 'applyInstruction', {
        instruction: 'Playwright cleanup.',
        ops: [
          {op: 'remove_nav_item', form: parentForm},
          {op: 'remove_nav_item', form: childForm},
          {op: 'remove_entity', name: child},
          {op: 'remove_entity', name: parent}
        ]
      });
    }
  });

});
