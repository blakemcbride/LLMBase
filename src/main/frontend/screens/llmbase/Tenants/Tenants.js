/* global $$, AGGrid, Server, Utils, DOMUtils */

'use strict';

(async function () {

    const WS = 'services/llmbase/TenantAdmin';

    const grid = new AGGrid('tenants-grid', [
        {headerName: 'Short Name', field: 'shortName', width: 18},
        {headerName: 'Company', field: 'name', width: 30},
        {headerName: 'Enabled', field: 'enabledFmt', width: 14},
        {headerName: 'Version', field: 'schemaVersion', width: 13},
        {headerName: 'Schema', field: 'tenantId', width: 25}
    ], 'tenantId');
    grid.show();

    async function updateGrid() {
        grid.clear();
        $$('tenants-toggle').disable();
        $$('tenants-delete').disable();
        $$('tenants-import').disable();
        $$('tenants-export').disable();
        const res = await Server.call(WS, 'list');
        if (res._Success) {
            $$('tn-master-version').setValue(String(res.masterVersion));
            for (const row of res.rows)
                row.enabledFmt = row.enabled ? 'Yes' : 'No';
            grid.addRecords(res.rows);
        }
    }

    grid.setOnSelectionChanged((rows) => {
        $$('tenants-toggle').enable(rows.length === 1);
        //  The administration tenant itself can never be deleted (the server
        //  refuses regardless), and holds no business application to move.
        $$('tenants-delete').enable(rows.length === 1  &&  rows[0].shortName !== 'admin');
        $$('tenants-import').enable(rows.length === 1  &&  rows[0].shortName !== 'admin');
        $$('tenants-export').enable(rows.length === 1  &&  rows[0].shortName !== 'admin');
    });

    $$('tenants-export').onclick(async () => {
        const row = grid.getSelectedRow();
        if (!row)
            return;
        const res = await Server.call(WS, 'exportScript', {tenantId: row.tenantId});
        if (!res._Success)
            return;
        //  The functionality leaves as a FILE (DOMUtils.downloadFile — the
        //  kiss download helper), ready for New Tenant / Import Script.
        DOMUtils.downloadFile(row.shortName + '-functionality.json',
                JSON.stringify(res.script, null, 2), 'application/json');
    });

    /**
     * The parsed script from a file-upload control, null when no file was
     * chosen, or the string 'invalid' when the file is not a build script.
     */
    async function scriptFromFile(ctlId) {
        const ctl = $$(ctlId);
        if (ctl.numberOfUploadFiles() === 0)
            return null;
        try {
            const script = JSON.parse(await ctl.uploadFile(0).text());
            if (!script  ||  !script.instructions)
                return 'invalid';
            return script;
        } catch (e) {
            return 'invalid';
        }
    }

    $$('tenants-import').onclick(() => {
        const row = grid.getSelectedRow();
        if (!row)
            return;
        $$('ti-target').setValue(row.shortName);
        $$('ti-script-file').clear();
        $$('ti-replay-mode').clear()
                .add('exact', 'Exact (identical structure, no LLM)')
                .add('reinterpret', 'Reinterpret (re-compile the English)');
        $$('ti-replay-mode').setValue('exact');
        Utils.popup_open('tenant-import-popup', 'ti-script-file');

        $$('ti-ok').onclick(async () => {
            const script = await scriptFromFile('ti-script-file');
            if (script === null) {
                Utils.showMessage('Error', 'Select an export file first.');
                return;
            }
            if (script === 'invalid') {
                Utils.showMessage('Error', 'That file is not a build script.');
                return;
            }
            Utils.waitMessage('Importing...');
            const res = await Server.call(WS, 'importScript', {
                tenantId: row.tenantId,
                script: script,
                replayMode: $$('ti-replay-mode').getValue() || 'exact'
            }).finally(() => Utils.waitMessageEnd());
            if (!res._Success)
                return;
            if (!res.ok) {
                Utils.showMessage('Import Failed', (res.problems || []).join('\n'));
                return;
            }
            Utils.popup_close();
            Utils.showMessage('Imported', res.applied + ' instruction(s) applied to "'
                    + row.shortName + '".');
        });

        $$('ti-cancel').onclick(() => Utils.popup_close());
    });

    $$('tenants-new').onclick(() => {
        $$('tn-short').clear();
        $$('tn-name').clear();
        $$('tn-user').clear();
        $$('tn-password').clear();
        $$('tn-password2').clear();
        $$('tn-script-file').clear();
        $$('tn-replay-mode').clear()
                .add('exact', 'Exact (identical copy, no LLM)')
                .add('reinterpret', 'Reinterpret (re-compile the English)');
        $$('tn-replay-mode').setValue('exact');
        Utils.popup_open('tenant-new-popup', 'tn-short');

        $$('tn-ok').onclick(async () => {
            if ($$('tn-short').isError('Short name'))
                return;
            if ($$('tn-name').isError('Company name'))
                return;
            if ($$('tn-user').isError('First admin user'))
                return;
            if ($$('tn-password').isError('Password'))
                return;
            if ($$('tn-password').getValue() !== $$('tn-password2').getValue()) {
                Utils.showMessage('Error', 'The passwords do not match.');
                return;
            }
            const data = {
                shortName: $$('tn-short').getValue().toLowerCase(),
                name: $$('tn-name').getValue(),
                firstUserName: $$('tn-user').getValue().toLowerCase(),
                firstUserPassword: $$('tn-password').getValue()
            };
            const script = await scriptFromFile('tn-script-file');
            if (script === 'invalid') {
                Utils.showMessage('Error', 'That file is not a build script.');
                return;
            }
            if (script) {
                data.script = script;
                data.replayMode = $$('tn-replay-mode').getValue() || 'exact';
            }
            Utils.waitMessage('Provisioning...');
            const res = await Server.call(WS, 'create', data)
                    .finally(() => Utils.waitMessageEnd());
            if (res._Success) {
                Utils.popup_close();
                updateGrid();
            }
        });

        $$('tn-cancel').onclick(() => Utils.popup_close());
    });

    $$('tenants-delete').onclick(() => {
        const row = grid.getSelectedRow();
        if (!row)
            return;
        if (row.shortName === 'admin') {
            Utils.showMessage('Not Allowed', 'The administration tenant cannot be deleted.');
            return;
        }
        Utils.yesNo('Are you sure?',
                'PERMANENTLY delete tenant "' + row.shortName + '" (' + row.name + ') and '
                + 'EVERYTHING it holds — users, records, memories, build history?  '
                + 'This cannot be undone.  (To lock a tenant out reversibly, disable it instead.)',
                async () => {
            Utils.waitMessage('Deleting...');
            const res = await Server.call(WS, 'delete', {tenantId: row.tenantId})
                    .finally(() => Utils.waitMessageEnd());
            if (res._Success)
                updateGrid();
        });
    });

    $$('tenants-toggle').onclick(() => {
        const row = grid.getSelectedRow();
        if (!row)
            return;
        const target = !row.enabled;
        Utils.yesNo('Confirm', (target ? 'Enable' : 'Disable') + ' tenant "' + row.shortName + '"?', async () => {
            const res = await Server.call(WS, 'setEnabled', {tenantId: row.tenantId, enabled: target});
            if (res._Success)
                updateGrid();
        });
    });

    updateGrid();

})();
