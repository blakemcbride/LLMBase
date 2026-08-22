// The master selector through the real UI: "I first select the client with a
// dropdown, then a grid shows that client's projects."  A scoped form puts the
// parent selector ON the screen as the first thing chosen — the list is empty
// and every control is dead until it is; picking a parent shows only that
// parent's records; the add/edit popup has no parent dropdown at all and new
// records are filed under the selection.  Entity names are unique per run; nav
// items are removed at the end so the demo tenant's shell stays clean.

const { test, expect } = require('@playwright/test');
const { login } = require('./helpers');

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

test.describe('scoped forms', () => {

  test('the parent is selected on the screen and drives everything', async ({ page, request }) => {
    const suffix = Date.now().toString(36);
    const client = 'pwclient' + suffix;
    const project = 'pwproject' + suffix;
    const clientForm = client + '_form';
    const projectForm = project + '_form';
    const clientLabel = 'Client ' + suffix;
    const projectLabel = 'Project ' + suffix;

    const uuid = await apiLogin(request);
    await api(request, uuid, 'services/llmbase/AppBuild', 'applyInstruction', {
      instruction: 'Playwright: clients, and projects selected by client first.',
      ops: [
        {op: 'define_entity', name: client, label: clientLabel, fields: [
          {name: 'client_name', type: 'text', required: true}
        ]},
        {op: 'define_entity', name: project, label: projectLabel, fields: [
          {name: 'project_name', type: 'text', required: true},
          {name: 'client', type: 'reference', entity: client, label: 'Client'}
        ]},
        {op: 'define_form', name: clientForm, entity: client, label: clientLabel},
        {op: 'define_form', name: projectForm, entity: project, label: projectLabel,
         scope_field: 'client'},
        {op: 'add_nav_item', form: clientForm},
        {op: 'add_nav_item', form: projectForm}
      ]
    });

    try {
      await login(page, 'demo', 'kiss', 'password');

      //  Two clients to choose between.
      await page.getByRole('button', { name: clientLabel }).click();
      await page.waitForSelector('#df-grid .ag-root-wrapper');
      for (const name of ['Acme ' + suffix, 'Globex ' + suffix]) {
        await page.click('#df-new');
        await page.waitForSelector('#df-f-client_name');
        await page.fill('#df-f-client_name', name);
        await page.click('#df-ok');
        await expect(page.locator('#df-grid')).toContainText(name);
      }

      //  The projects screen opens with the selector visible and everything else
      //  inert — nothing happens until a client is chosen.
      await page.getByRole('button', { name: projectLabel }).click();
      await page.waitForSelector('#df-grid .ag-root-wrapper');
      await expect(page.locator('#df-scope-bar')).toBeVisible();
      await expect(page.locator('#df-scope-label')).toContainText('Client');
      await expect(page.locator('#df-new')).toBeDisabled();
      await expect(page.locator('#df-search-go')).toBeDisabled();

      //  Choose Acme; now the screen works.
      await page.selectOption('#df-scope', { label: 'Acme ' + suffix });
      await expect(page.locator('#df-new')).toBeEnabled();

      //  The popup has NO client dropdown — the selection above implies it.
      await page.click('#df-new');
      await page.waitForSelector('#df-f-project_name');
      await expect(page.locator('#df-f-client')).toHaveCount(0);
      await page.fill('#df-f-project_name', 'Acme Rollout ' + suffix);
      await page.click('#df-ok');
      await expect(page.locator('#df-grid')).toContainText('Acme Rollout ' + suffix);

      //  A second client's project is filed under that client instead.
      await page.selectOption('#df-scope', { label: 'Globex ' + suffix });
      await expect(page.locator('#df-grid')).not.toContainText('Acme Rollout ' + suffix);
      await page.click('#df-new');
      await page.waitForSelector('#df-f-project_name');
      await page.fill('#df-f-project_name', 'Globex Portal ' + suffix);
      await page.click('#df-ok');
      await expect(page.locator('#df-grid')).toContainText('Globex Portal ' + suffix);

      //  Each client sees only its own projects.
      await page.selectOption('#df-scope', { label: 'Acme ' + suffix });
      await expect(page.locator('#df-grid')).toContainText('Acme Rollout ' + suffix);
      await expect(page.locator('#df-grid')).not.toContainText('Globex Portal ' + suffix);

      //  Back to "(select)" and the screen goes inert again.
      await page.selectOption('#df-scope', { label: '(select)' });
      await expect(page.locator('#df-new')).toBeDisabled();
      await expect(page.locator('#df-grid')).not.toContainText('Acme Rollout ' + suffix);
    } finally {
      await api(request, uuid, 'services/llmbase/AppBuild', 'applyInstruction', {
        instruction: 'Playwright cleanup.',
        ops: [
          {op: 'remove_nav_item', form: clientForm},
          {op: 'remove_nav_item', form: projectForm},
          {op: 'remove_entity', name: project},
          {op: 'remove_entity', name: client}
        ]
      });
    }
  });

});
