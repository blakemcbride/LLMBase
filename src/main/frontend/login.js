
/* global $$, Server, Router, Utils */

'use strict';

(function () {

    //  The form must never submit itself (the code below handles it).  Done here rather than
    //  with an inline onsubmit= attribute, which the Content-Security-Policy blocks.
    document.getElementById('username').form.addEventListener('submit', e => e.preventDefault());

    //  Reaching the login screen ends any existing session so a fresh login is required
    //  (e.g. when the user backs into it from inside the app).
    Server.clearSession();

    async function login() {
        if ($$('company').isError('Company'))
            return;
        if ($$('username').isError('Username'))
            return;
        if ($$('password').isError('Password'))
            return;

        const data = {
            company: $$('company').getValue().toLowerCase(),
            username: $$('username').getValue().toLowerCase(),
            password: $$('password').getValue()
        };
        const res = await Server.call('', 'Login', data);
        if (res._Success) {
            Server.setUUID(res.uuid);
            Server.setBootId(res._BootId);   //  record the server instance this session belongs to
            //  Cache the permission set now (synchronously, before any navigation) so
            //  screens can gate their actions without racing the shell's async refresh.
            Utils.saveData('llmbasePermissions', res.permissions || []);
            //  Go where the user was originally headed (deep link), else the home shell.
            //  go() (push) so the browser Back button returns to the login screen.
            Router.go(Router.returnTarget());
        } else {
            $$('password').clear().focus();
        }
    }

    $$('login').onclick(login);

    $$('company').onEnter(function () {
        $$('username').focus();
    });

    $$('username').onEnter(function () {
        $$('password').focus();
    });

    $$('password').onEnter(function () {
        login();
    });

    $$('company').focus();

})();
