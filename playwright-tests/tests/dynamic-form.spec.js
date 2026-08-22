// The BUILT application through the real UI (LLMBase-Spec.md M4): an app built
// by ops through the API appears as nav buttons and generic CRUD forms —
// create/edit with an encrypted field, reorder via a catalog op, and
// relationship assignment.  Entity names are unique per run; nav items are
// removed at the end so the demo tenant's shell stays clean.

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

test.describe('dynamic forms', () => {

  test('a built app is usable end-to-end through the generic UI', async ({ page, request }) => {
    const suffix = Date.now().toString(36);
    const emp = 'pwemp' + suffix;
    const proj = 'pwproj' + suffix;
    const rel = 'pwrel' + suffix;
    const empForm = emp + '_form';
    const projForm = proj + '_form';
    const empLabel = 'Emp ' + suffix;
    const projLabel = 'Proj ' + suffix;

    //  Build the app by ops (the M5 builder will compile English to these).
    const uuid = await apiLogin(request);
    await api(request, uuid, 'services/llmbase/AppBuild', 'applyInstruction', {
      instruction: 'Playwright: employees with an encrypted SSN, projects, assignment.',
      ops: [
        {op: 'define_entity', name: emp, label: empLabel, fields: [
          {name: 'name', type: 'text', required: true},
          {name: 'home_address', type: 'text'},
          {name: 'start_date', type: 'date'},
          {name: 'ssn', type: 'text', encrypted: true, label: 'SSN'}
        ]},
        {op: 'define_entity', name: proj, label: projLabel, fields: [
          {name: 'name', type: 'text', required: true}
        ]},
        {op: 'define_relationship', name: rel, from: emp, to: proj},
        {op: 'define_form', name: empForm, entity: emp, label: empLabel},
        {op: 'define_form', name: projForm, entity: proj, label: projLabel},
        {op: 'add_nav_item', form: empForm},
        {op: 'add_nav_item', form: projForm}
      ]
    });

    try {
      //  The new buttons are on the shell.
      await login(page, 'demo', 'kiss', 'password');
      const empButton = page.locator('#llmbase-dynamic-nav input[type="button"], #llmbase-dynamic-nav button')
          .filter({ hasText: empLabel });
      await expect(empButton.or(page.getByRole('button', { name: empLabel }))).toBeVisible();

      //  A project to assign later (through the generic form).
      await page.getByRole('button', { name: projLabel }).click();
      await page.waitForSelector('#df-grid .ag-root-wrapper');
      await page.click('#df-new');
      await page.waitForSelector('#df-f-name');
      await page.fill('#df-f-name', 'Apollo ' + suffix);
      await page.click('#df-ok');
      await expect(page.locator('#df-grid')).toContainText('Apollo ' + suffix);

      //  Create an employee; the SSN is masked in the grid but round-trips.
      await page.getByRole('button', { name: empLabel }).click();
      await page.waitForSelector('#df-grid .ag-root-wrapper');
      await page.click('#df-new');
      await page.waitForSelector('#df-f-name');
      await page.fill('#df-f-name', 'Jane ' + suffix);
      await page.fill('#df-f-home_address', '12 Elm St');
      await page.fill('#df-f-start_date', '08/01/2026');
      await page.fill('#df-f-ssn', '987-65-4321');
      await page.click('#df-ok');
      await expect(page.locator('#df-grid')).toContainText('Jane ' + suffix);
      await expect(page.locator('#df-grid')).toContainText('•••••');
      await expect(page.locator('#df-grid')).not.toContainText('987-65-4321');

      //  Edit round-trips the decrypted value and saves a change.
      await page.locator('#df-grid .ag-row', { hasText: 'Jane ' + suffix }).first().dblclick();
      await expect(page.locator('#df-f-ssn')).toHaveValue('987-65-4321');
      await page.fill('#df-f-home_address', '99 Oak Ave');
      await page.click('#df-ok');
      await expect(page.locator('#df-grid')).toContainText('99 Oak Ave');

      //  Assign the employee to the project through the junction popup.
      await page.locator('#df-grid .ag-row', { hasText: 'Jane ' + suffix }).first().click();
      await page.getByRole('button', { name: 'Assign ' + proj }).click();
      await page.waitForSelector('#df-assign-list');
      const assignRow = page.locator('#df-assign-list > div', { hasText: 'Apollo ' + suffix }).first();
      await assignRow.locator('input[type="checkbox"]').check();
      await page.click('#df-assign-ok');
      await expect(page.locator('#df-assign-popup')).toBeHidden();

      //  "I like the fields in a different order" — one op, then reload.
      await api(request, uuid, 'services/llmbase/AppBuild', 'applyInstruction', {
        instruction: 'Playwright: reorder the employee form.',
        ops: [{op: 'reorder_form_fields', form: empForm,
               order: ['name', 'start_date', 'home_address', 'ssn']}]
      });
      await page.reload();
      await page.waitForSelector('#df-grid .ag-root-wrapper');
      await page.click('#df-new');
      await page.waitForSelector('#df-f-name');
      const labels = await page.locator('#df-fields .df-label').allTextContents();
      expect(labels.map(s => s.replace(':', '').replace('*', '').trim()))
          .toEqual(['Name', 'Start Date', 'Home Address', 'SSN']);
      await page.click('#df-cancel');

      //  Delete through the generic form.
      await page.locator('#df-grid .ag-row', { hasText: 'Jane ' + suffix }).first().click();
      await page.click('#df-delete');
      await page.waitForSelector('#yesno-modal');
      await page.click('#yesno-yes');
      await expect(page.locator('#df-grid')).not.toContainText('Jane ' + suffix);
    } finally {
      //  Keep the demo shell tidy across runs: drop the nav buttons and hide
      //  the run's entities (their tables stay, like all soft removes).
      await api(request, uuid, 'services/llmbase/AppBuild', 'applyInstruction', {
        instruction: 'Playwright cleanup.',
        ops: [
          {op: 'remove_nav_item', form: empForm},
          {op: 'remove_nav_item', form: projForm},
          {op: 'remove_relationship', name: rel},
          {op: 'remove_entity', name: emp},
          {op: 'remove_entity', name: proj}
        ]
      });
    }
  });

});
