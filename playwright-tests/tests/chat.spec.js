// The conversational agent through the real chat screen (kernel: system
// self-knowledge + remembered information).

const { test, expect } = require('@playwright/test');
const { login, openChat } = require('./helpers');

test.describe('chat workspace', () => {

  test('answers a question about the system from the self-model', async ({ page }) => {
    await login(page, 'demo', 'kiss', 'password');
    await openChat(page);

    await page.fill('#chat-input', 'What is this system?');
    await page.click('#chat-send');

    await expect(page.locator('#chat-transcript')).toHaveValue(/business system kernel/, { timeout: 15000 });
    await expect(page.locator('#chat-evidence-grid')).toContainText('system');
  });

  test('remembers and recalls; memory evidence opens the Memories screen', async ({ page }) => {
    const value = 'PWColor' + Date.now();

    await login(page, 'demo', 'kiss', 'password');
    await openChat(page);

    //  Remember through chat.
    await page.fill('#chat-input', 'My playwright color is ' + value + '.');
    await page.click('#chat-send');
    await expect(page.locator('#chat-transcript')).toHaveValue(/I'll remember that/, { timeout: 15000 });

    //  Recall it deterministically.
    await page.fill('#chat-input', 'What is my playwright color?');
    await page.click('#chat-send');
    await expect(page.locator('#chat-transcript')).toHaveValue(new RegExp(value), { timeout: 15000 });

    //  The memory evidence row opens the Memories screen.
    await page.locator('#chat-evidence-grid .ag-row', { hasText: 'memory' }).first().dblclick();
    await page.waitForSelector('#memories-grid .ag-root-wrapper');
    await expect(page.locator('#memories-grid')).toContainText('playwright color');
  });

  test('Use and Build keep separate histories that survive navigation; Clear empties one',
      async ({ page }) => {
    //  Letters-only and unique per run (the mock grammar's entity words are [a-z]+).
    const plural = 'ph' + Date.now().toString().split('')
        .map(d => 'abcdefghij'[Number(d)]).join('').slice(-8) + 's';

    await login(page, 'demo', 'kiss', 'password');
    await openChat(page);

    //  A Use-mode exchange.
    await page.fill('#chat-input', 'What is this system?');
    await page.click('#chat-send');
    await expect(page.locator('#chat-transcript')).toHaveValue(/business system kernel/,
        { timeout: 15000 });

    //  Build mode is a SEPARATE dialogue: its transcript starts empty.
    await page.check('#chat-build-mode');
    await expect(page.locator('#chat-transcript')).toHaveValue('');

    await page.fill('#chat-input', `I have ${plural}. With these ${plural}, I keep `
        + `their name, home address, and start date.`);
    await page.click('#chat-send');
    await expect(page.locator('#chat-transcript')).toHaveValue(/PLAN:/, { timeout: 15000 });
    //  Discard: this test proves the histories, it must not change the application.
    await page.click('#chat-discard');
    await expect(page.locator('#chat-transcript')).toHaveValue(/Plan discarded/);

    //  Switching back shows the Use dialogue, holding none of the Build one.
    await page.uncheck('#chat-build-mode');
    await expect(page.locator('#chat-transcript')).toHaveValue(/business system kernel/);
    await expect(page.locator('#chat-transcript')).not.toHaveValue(/PLAN:/);

    //  Both survive leaving the screen and coming back.
    await page.click('#llmbase-nav-memories');
    await expect(page.locator('#chat-input')).toHaveCount(0);
    await openChat(page);
    await expect(page.locator('#chat-transcript')).toHaveValue(/business system kernel/);
    await page.check('#chat-build-mode');
    await expect(page.locator('#chat-transcript')).toHaveValue(/Plan discarded/);

    //  Clear empties the mode being shown — and only that one.
    await page.click('#chat-clear');
    await page.click('#yesno-yes');
    await expect(page.locator('#chat-transcript')).toHaveValue('');
    await page.uncheck('#chat-build-mode');
    await expect(page.locator('#chat-transcript')).toHaveValue(/business system kernel/);
  });

});
