// Shared helpers for LLMBase browser tests.

const { expect } = require('@playwright/test');

/**
 * Log in through the real login screen.  Lands on the LLMBase shell.
 */
async function login(page, company, username, password) {
  await page.goto('/');
  await page.waitForSelector('#company');
  //  The fields are in the DOM before login.js has run, and login.js focuses the
  //  company field as its last act — the same "handlers are bound" signal
  //  openChat() uses.  Filling before that can land in a control the screen is
  //  still rebuilding, which shows up later as a garbled company or an empty
  //  password.
  await expect(page.locator('#company')).toBeFocused();
  await page.fill('#company', company);
  await page.fill('#username', username);
  await page.fill('#password', password);
  await page.click('#login');
  //  The shell's nav is the signal we're in.  Wait on Logout — the one button every
  //  branch leaves visible; the shell hides tenant-inappropriate buttons (e.g. the
  //  whole business nav for the admin tenant) as soon as permissions load, so a
  //  button like Dashboard can already be hidden by the time we poll for it.
  await page.waitForSelector('#llmbase-nav-logout');
  //  The nav ignores clicks until the shell has loaded the user's permissions.
  await page.waitForFunction(() => Utils.getData('llmbasePermissions'));
  await serverIdle(page);
}

/**
 * Open the Chat screen and wait until it is READY, not merely present.  The
 * screen's HTML is in the DOM before Chat.js has been fetched and run, and
 * Chat.js wires Send / the Build-mode checkbox and focuses the input as its last
 * act — so a fill or click landing in that window is silently dropped.  The
 * focused input is that "ready" signal.
 */
async function openChat(page) {
  await page.click('#llmbase-nav-chat');
  await page.waitForSelector('#chat-input');
  await expect(page.locator('#chat-input')).toBeFocused();
}

/**
 * Log out via the shell nav (ends up back on the login screen).
 */
async function logout(page) {
  await page.click('#llmbase-nav-logout');
  await page.waitForSelector('#company');
}

/**
 * Wait until no server call is in progress.  Kiss ignores button clicks during a
 * call (it prevents double submission), so a click made while a screen is still
 * loading its data does nothing.
 */
async function serverIdle(page) {
  await page.waitForFunction(() => Utils.suspendDepth === 0);
}

module.exports = { login, logout, openChat, serverIdle };
