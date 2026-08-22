/* global Router */

'use strict';

/**
 * Application route table.
 *
 * This file is owned by the application — add a route here for each addressable
 * screen.  See kiss/Router.js for the route-definition format.  Routes are
 * registered at load; index.js calls Router.start() once components are ready.
 *
 * Convention: every screen that takes input names its first control in `focus`,
 * so the cursor is already there when the screen opens.  Screens that are pure
 * grids have nothing to focus, and the built-application screen chooses its own
 * (its controls depend on the form it is rendering).
 */

(function () {

    //  Device-aware page selection.
    function loginPage() {
        return (screen.height * screen.width < 600000) ? 'mobile/login' : 'login';
    }
    function homePage() {
        return (screen.height * screen.width < 600000) ? 'mobile/page1' : 'screens/llmbase/Shell/Shell';
    }

    //  Full-body screens
    Router.add('/login', { page: loginPage, auth: false });
    Router.add('/',      { page: homePage });
    Router.add('/llmbase',   { page: 'screens/llmbase/Shell/Shell' });

    //  BUILT application forms: one generic route; the form name is the parameter
    //  and the screen renders entirely from the catalog (LLMBase-Spec.md M4).
    Router.add('/llmbase/app/:form', { page: 'screens/llmbase/DynamicForm/DynamicForm', shell: '/llmbase', tag: 'llmbase-screen-area' });

    //  Kernel sub-screens, loaded into the shell's content region
    Router.add('/llmbase/dashboard', { page: 'screens/llmbase/Dashboard/Dashboard', shell: '/llmbase', tag: 'llmbase-screen-area' });
    Router.add('/llmbase/chat',      { page: 'screens/llmbase/Chat/Chat',           shell: '/llmbase', tag: 'llmbase-screen-area', focus: 'chat-input' });
    Router.add('/llmbase/memories',  { page: 'screens/llmbase/Memories/Memories',   shell: '/llmbase', tag: 'llmbase-screen-area' });
    Router.add('/llmbase/build',     { page: 'screens/llmbase/BuildLog/BuildLog',   shell: '/llmbase', tag: 'llmbase-screen-area' });
    Router.add('/llmbase/observability', { page: 'screens/llmbase/Observability/Observability', shell: '/llmbase', tag: 'llmbase-screen-area' });
    Router.add('/llmbase/users',     { page: 'screens/llmbase/Users/Users',         shell: '/llmbase', tag: 'llmbase-screen-area' });
    Router.add('/llmbase/audit',     { page: 'screens/llmbase/Audit/Audit',         shell: '/llmbase', tag: 'llmbase-screen-area', focus: 'audit-actor' });
    Router.add('/llmbase/tenants',   { page: 'screens/llmbase/Tenants/Tenants',     shell: '/llmbase', tag: 'llmbase-screen-area' });
    Router.add('/llmbase/llm-settings', { page: 'screens/llmbase/LlmSettings/LlmSettings', shell: '/llmbase', tag: 'llmbase-screen-area', focus: 'lls-provider' });
    Router.add('/llmbase/password',  { page: 'screens/llmbase/ChangePassword/ChangePassword', shell: '/llmbase', tag: 'llmbase-screen-area', focus: 'cp-current' });

    //  File-based fallback: any URL that matches none of the routes above is loaded as a
    //  screen under 'screens', into the shell's content region.  A ?tag= on the URL (or
    //  Router.go(path, tag)) overrides the region.
    Router.setScreenRoot('screens', { shell: '/llmbase', tag: 'llmbase-screen-area' });

})();
