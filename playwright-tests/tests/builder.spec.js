// The builder conversation (LLMBase-Spec.md M5): the canonical narrative typed
// into Build mode — plan shown, Apply makes it so.  Names are letters-only and
// unique per run (and per browser) so parallel runs never collide.  NOTE: the
// demo tenant is configured with a LIVE provider, so this test is subject to
// model nondeterminism (the "I assign Xs to Ys" sentence is occasionally
// refused with "I could not turn that into build operations"); retries absorb
// it.  See AI/ApplicationDetails.md, Browser Tests.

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

//  Letters-only unique suffix (the mock grammar's entity words are [a-z]+).
function lettersSuffix() {
  return Date.now().toString().split('').map(d => 'abcdefghij'[Number(d)]).join('').slice(-8);
}

test.describe('build mode', () => {

  test('the narrative builds the app through chat', async ({ page, request }) => {
    //  Six compile-and-apply round trips plus a reload and two form visits, on a
    //  backend shared with the other worker: well past the 30s default.
    test.setTimeout(120000);
    const sfx = lettersSuffix();
    const singular = 'pw' + sfx;          // e.g. pwbcdefghi
    const plural = singular + 's';
    const projSingular = singular + 'proj';
    const projPlural = projSingular + 's';
    const codeField = sfx + '_code';

    await login(page, 'demo', 'kiss', 'password');
    await openChat(page);
    await page.check('#chat-build-mode');

    //  The Build-mode transcript persists across screens, so "contains PLAN:" /
    //  "contains Applied" would match text left by an EARLIER instruction and let
    //  the test run ahead of the build it is waiting on.  Wait on the pending-plan
    //  buttons and on the count of applied builds going up by one instead.
    async function appliedCount() {
      const transcript = await page.locator('#chat-transcript').inputValue();
      return (transcript.match(/Applied \(build #\d+\)/g) || []).length;
    }

    async function instruct(text) {
      const before = await appliedCount();
      await page.fill('#chat-input', text);
      await page.click('#chat-send');
      //  Apply appears only when a plan compiled: the real signal, and the same
      //  budget the (unbounded) click on it used to have.
      await expect(page.locator('#chat-apply')).toBeVisible({ timeout: 30000 });
      await page.click('#chat-apply');
      await expect.poll(appliedCount, { timeout: 15000, intervals: [100, 200, 300, 500] })
          .toBe(before + 1);
    }

    try {
      //  The narrative, sentence by sentence.
      await instruct(`I have ${plural}. With these ${plural}, I keep their name, `
          + `home address, ${sfx} code, and start date.`);
      await instruct(`I also store the ${singular}'s social security number. `
          + `That number must be encrypted.`);
      await instruct(`I need an input form for these ${plural}. Add a button to get to the form.`);
      await instruct(`I want to track ${projPlural}. For each ${projSingular} I keep a name.`);
      await instruct(`I assign ${plural} to ${projPlural}.`);

      //  The new button is real: reload the shell and use the built form.
      await page.reload();
      await page.waitForSelector('#llmbase-nav-chat');
      const navButton = page.getByRole('button', { name: new RegExp(singular, 'i') }).first();
      await expect(navButton).toBeVisible();
      await navButton.click();
      await page.waitForSelector('#df-grid .ag-root-wrapper');
      await page.click('#df-new');
      await page.waitForSelector('#df-f-name');
      await page.fill('#df-f-name', 'Built By Chat');
      await page.fill('#df-f-social_security_number', '111-22-3333');
      await page.click('#df-ok');
      await expect(page.locator('#df-grid')).toContainText('Built By Chat');
      await expect(page.locator('#df-grid')).toContainText('•••••');
      await expect(page.locator('#df-grid')).not.toContainText('111-22-3333');

      //  "I like the fields in a different order" — through chat, then reload.
      await openChat(page);
      await page.check('#chat-build-mode');
      await instruct(`I like the fields in a different order: start date, name, `
          + `home address, ${sfx} code, social security number.`);
      await page.getByRole('button', { name: new RegExp(singular, 'i') }).first().click();
      await page.waitForSelector('#df-grid .ag-root-wrapper');
      await page.click('#df-new');
      await page.waitForSelector('#df-f-name');
      const labels = await page.locator('#df-fields .df-label').allTextContents();
      expect(labels[0]).toContain('Start Date');
      expect(labels[1]).toContain('Name');
      await page.click('#df-cancel');
    } finally {
      //  Keep the demo shell tidy across runs.
      const uuid = await apiLogin(request);
      await api(request, uuid, 'services/llmbase/AppBuild', 'applyInstruction', {
        instruction: 'Playwright builder cleanup.',
        ops: [
          {op: 'remove_nav_item', form: plural},
          {op: 'remove_relationship', name: singular + '_' + projSingular},
          {op: 'remove_entity', name: singular},
          {op: 'remove_entity', name: projSingular}
        ]
      });
    }
  });

});
