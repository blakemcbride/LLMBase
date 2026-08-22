/* global $$, Server */

'use strict';

(async function () {

    const res = await Server.call('services/llmbase/Health', 'status');
    if (!res._Success)
        return;

    //  One line per LLM: "provider / model (up)" — or why it isn't usable.
    function providerLine(p) {
        if (!p  ||  !p.configured)
            return '(not configured)';
        return p.provider + (p.model ? ' / ' + p.model : '')
                + (p.up ? ' (up)' : ' (down' + (p.detail ? ' — ' + p.detail : '') + ')');
    }

    $$('hs-version').setValue(res.version + (res.revision ? ' (r' + res.revision + ')' : ''));
    $$('hs-llm').setValue(providerLine(res.llm));
    $$('hs-embeddings').setValue(providerLine(res.embeddings));
    $$('hs-db').setValue(res.databaseType ? res.databaseType : '(none)');
    $$('hs-time').setValue(res.serverTime);

})();
