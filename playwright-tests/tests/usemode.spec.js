// Use mode over the built application (LLMBase-Spec.md M9): conversational
// record entry and listing through the real chat, against the demo tenant's
// deterministic mock provider.

const { test, expect } = require('@playwright/test');
const { login, openChat } = require('./helpers');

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
  return (await res.json()).uuid;
}

function lettersSuffix() {
  return Date.now().toString().split('').map(d => 'abcdefghij'[Number(d)]).join('').slice(-8);
}

test.describe('use mode', () => {

  test('records are added and listed through conversation', async ({ page, request }) => {
    const sfx = lettersSuffix();
    const entity = 'um' + sfx;
    const form = entity + 's';

    const uuid = await apiLogin(request);
    await api(request, uuid, 'services/llmbase/AppBuild', 'applyInstruction', {
      instruction: 'Playwright use-mode entity.',
      ops: [
        {op: 'define_entity', name: entity, fields: [
          {name: 'name', type: 'text', required: true}
        ]},
        {op: 'define_form', name: form, entity: entity}
      ]
    });

    try {
      await login(page, 'demo', 'kiss', 'password');
      await openChat(page);

      //  Conversational create.
      await page.fill('#chat-input', `Add a ${entity} named Chat Made Me.`);
      await page.click('#chat-send');
      await expect(page.locator('#chat-transcript'))
          .toHaveValue(/Added .*Chat Made Me/, { timeout: 15000 });
      await expect(page.locator('#chat-evidence-grid')).toContainText('record');

      //  Conversational list.
      await page.fill('#chat-input', `List the ${entity}s.`);
      await page.click('#chat-send');
      await expect(page.locator('#chat-transcript'))
          .toHaveValue(/1 .* record\(s\): Chat Made Me/, { timeout: 15000 });

      //  The record evidence navigates to the built form.
      await page.locator('#chat-evidence-grid .ag-row', { hasText: 'record' }).first().dblclick();
      await page.waitForSelector('#df-grid .ag-root-wrapper');
      await expect(page.locator('#df-grid')).toContainText('Chat Made Me');

      //  "Edit <records>" points at the form and its evidence row OPENS it
      //  (the owner's live transcript, 2026-07-23).
      await openChat(page);
      await page.fill('#chat-input', `Edit the ${entity}s`);
      await page.click('#chat-send');
      await expect(page.locator('#chat-transcript'))
          .toHaveValue(/no navigation button yet/, { timeout: 15000 });
      await page.locator('#chat-evidence-grid .ag-row', { hasText: 'Open:' }).first().dblclick();
      await page.waitForSelector('#df-grid .ag-root-wrapper');
      await expect(page.locator('#df-grid')).toContainText('Chat Made Me');
    } finally {
      await api(request, uuid, 'services/llmbase/AppBuild', 'applyInstruction', {
        instruction: 'Playwright use-mode cleanup.',
        ops: [{op: 'remove_entity', name: entity}]
      });
    }
  });

});
