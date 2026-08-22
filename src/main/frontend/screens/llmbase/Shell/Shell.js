/* global $$, Server, Router, Utils, DOMUtils */

'use strict';

(async function () {

    //  Navigation buttons for the BUILT application (from the catalog).  The
    //  buttons are data-driven Kiss tags injected then activated with
    //  Utils.rescan() — the documented mechanism for dynamic controls (the
    //  one DOMUtils call is the approved injection-point exception; labels go
    //  in via setValue, never into the HTML, so data cannot inject markup).
    async function loadDynamicNav() {
        const res = await Server.call('services/llmbase/AppData', 'nav');
        if (!res._Success  ||  !res.nav  ||  res.nav.length === 0)
            return;
        let html = '';
        for (let i = 0; i < res.nav.length; i++)
            html += `<push-button class="llmbase-nav-button" id="llmbase-dyn-nav-${i}"></push-button>`;
        DOMUtils.html('llmbase-dynamic-nav', html);
        Utils.rescan();
        res.nav.forEach((item, i) => {
            $$('llmbase-dyn-nav-' + i).setValue(item.label);
            $$('llmbase-dyn-nav-' + i).onclick(() => Router.go('/llmbase/app/' + item.form));
        });
    }

    //  Navigation goes through the router so each area has its own URL
    //  (deep-linkable, Back/Forward navigate between them).
    $$('llmbase-nav-dashboard').onclick(function () {
        Router.go('/llmbase/dashboard');
    });

    $$('llmbase-nav-chat').onclick(function () {
        Router.go('/llmbase/chat');
    });

    $$('llmbase-nav-memories').onclick(function () {
        Router.go('/llmbase/memories');
    });

    $$('llmbase-nav-build').onclick(function () {
        Router.go('/llmbase/build');
    });

    $$('llmbase-nav-users').onclick(function () {
        Router.go('/llmbase/users');
    });

    $$('llmbase-nav-llm').onclick(function () {
        Router.go('/llmbase/llm-settings');
    });

    $$('llmbase-nav-observability').onclick(function () {
        Router.go('/llmbase/observability');
    });

    $$('llmbase-nav-audit').onclick(function () {
        Router.go('/llmbase/audit');
    });

    $$('llmbase-nav-tenants').onclick(function () {
        Router.go('/llmbase/tenants');
    });

    //  Available to every logged-in user (any tenant, any role).
    $$('llmbase-nav-password').onclick(function () {
        Router.go('/llmbase/password');
    });

    $$('llmbase-nav-logout').onclick(function () {
        Server.logout();
    });

    //  Show only the areas the user may use (display only — the server enforces
    //  every permission regardless).  Cached per session for the other screens.
    const res = await Server.call('services/llmbase/Security', 'myPermissions');
    if (res._Success) {
        const perms = res.permissions;
        Utils.saveData('llmbasePermissions', perms);

        //  The administration company's sole purpose is to administer tenants and its own
        //  users, so its users see only those two screens.  Membership in the 'admin' tenant
        //  is the gate for tenant administration (the server enforces it regardless).
        const isAdminTenant = res.tenantShortName === 'admin';
        const businessNav = ['dashboard', 'chat', 'memories', 'build', 'audit', 'observability'];

        if (isAdminTenant) {
            for (const n of businessNav)
                $$('llmbase-nav-' + n).show(false);
            $$('llmbase-nav-tenants').show(true);
            $$('llmbase-nav-llm').show(false);                 // tenants configure their own LLM
            $$('llmbase-nav-users').setValue('Admin Users');   // admin tenant manages its own administrators
            $$('llmbase-nav-users').show(true);
        } else {
            $$('llmbase-nav-tenants').show(false);
            $$('llmbase-nav-users').show(perms.includes('llmbase.user.admin'));
            $$('llmbase-nav-llm').show(perms.includes('llmbase.admin'));
            $$('llmbase-nav-audit').show(perms.includes('llmbase.admin'));
            $$('llmbase-nav-observability').show(perms.includes('llmbase.admin'));
            $$('llmbase-nav-build').show(perms.includes('llmbase.admin'));

            //  The BUILT application's own buttons.
            loadDynamicNav();

            //  Every tenant must configure its own LLMs (chat and embeddings).  If this
            //  one hasn't (validly) done so, say so up front and take an administrator
            //  straight to the settings screen.
            const llm = await Server.call('services/llmbase/LlmSettings', 'status');
            if (llm._Success  &&  !llm.configured) {
                if (llm.canConfigure) {
                    await Utils.showMessage('LLM Setup Required',
                            'Your organization has not configured its language model yet.  '
                            + 'Taking you to the LLM Settings screen.');
                    Router.go('/llmbase/llm-settings');
                } else
                    Utils.showMessage('LLM Setup Required',
                            'Your organization has not configured its language model yet.  '
                            + 'Please contact your administrator.');
            }
        }
    }

})();
