/* global $$, AGGrid, Server, Utils, DateTimeUtils, DOMUtils */

'use strict';

(async function () {

    const WS = 'services/llmbase/AppBuild';

    const grid = new AGGrid('bl-grid', [
        {headerName: '#', field: 'seq', width: 8},
        {headerName: 'Instruction', field: 'instruction_text', width: 60},
        {headerName: 'By', field: 'applied_by', width: 14},
        {headerName: 'When', field: 'whenFmt', width: 18}
    ], 'seq');
    grid.show();

    grid.setOnSelectionChanged(rows => $$('bl-view').enable(rows.length === 1));
    $$('bl-view').disable();

    const res = await Server.call(WS, 'log');
    if (res._Success) {
        for (const row of res.rows)
            row.whenFmt = (typeof row.applied_at === 'number')
                    ? DateTimeUtils.formatDate(row.applied_at) : '';
        grid.addRecords(res.rows);
    }

    function showOps(row) {
        try {
            $$('bl-ops-text').setValue(JSON.stringify(JSON.parse(row.ops_json), null, 2));
        } catch (e) {
            $$('bl-ops-text').setValue(row.ops_json);
        }
        $$('bl-ops-text').readOnly();
        Utils.popup_open('bl-ops-popup');
    }

    $$('bl-view').onclick(() => {
        const row = grid.getSelectedRow();
        if (row)
            showOps(row);
    });
    grid.setOnRowDoubleClicked(() => {
        const row = grid.getSelectedRow();
        if (row)
            showOps(row);
    });
    $$('bl-ops-close').onclick(() => Utils.popup_close('bl-ops-popup'));

    $$('bl-export').onclick(async () => {
        const r = await Server.call(WS, 'exportScript');
        if (!r._Success)
            return;
        //  The functionality leaves as a FILE, ready for New Tenant /
        //  Import Script on the Tenants screen or Import Build Script here.
        DOMUtils.downloadFile('functionality.json',
                JSON.stringify(r.script, null, 2), 'application/json');
    });

    $$('bl-import').onclick(() => {
        $$('bl-import-file').clear();
        $$('bl-import-mode').clear()
                .add('exact', 'Exact (identical structure, no LLM)')
                .add('reinterpret', 'Reinterpret (re-compile the English)');
        $$('bl-import-mode').setValue('exact');
        Utils.popup_open('bl-import-popup', 'bl-import-file');
    });

    $$('bl-import-ok').onclick(async () => {
        if ($$('bl-import-file').numberOfUploadFiles() === 0) {
            Utils.showMessage('Error', 'Select an export file first.');
            return;
        }
        let script;
        try {
            script = JSON.parse(await $$('bl-import-file').uploadFile(0).text());
            if (!script  ||  !script.instructions)
                throw new Error('not a script');
        } catch (e) {
            Utils.showMessage('Error', 'That file is not a build script.');
            return;
        }
        Utils.waitMessage('Importing...');
        const r = await Server.call(WS, 'applyScript', {
            script: script,
            replayMode: $$('bl-import-mode').getValue() || 'exact'
        }).finally(() => Utils.waitMessageEnd());
        if (!r._Success)
            return;
        if (!r.ok) {
            Utils.showMessage('Import Failed', (r.problems || []).join('\n'));
            return;
        }
        Utils.popup_close('bl-import-popup');
        await Utils.showMessage('Imported', r.applied
                + ' instruction(s) applied.  Reload the page to see the new navigation.');
        location.reload();
    });

    $$('bl-import-cancel').onclick(() => Utils.popup_close('bl-import-popup'));

})();
