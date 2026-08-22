/* global $$, AGGrid, Server, Utils, DateTimeUtils */

'use strict';

(async function () {

    const WS = 'services/llmbase/Memory';

    const grid = new AGGrid('memories-grid', [
        {headerName: 'Scope', field: 'scopeFmt', width: 20},
        {headerName: 'Key', field: 'keyFmt', width: 30},
        {headerName: 'Value', field: 'mem_value', width: 60},
        {headerName: 'Updated', field: 'updatedFmt', width: 25}
    ], 'id');
    grid.show();

    let canWriteTenant = false;

    function mayTouch(row) {
        return row  &&  (row.scope === 'user'  ||  canWriteTenant);
    }

    async function updateGrid() {
        grid.clear();
        $$('memories-edit').disable();
        $$('memories-delete').disable();
        const res = await Server.call(WS, 'list');
        if (!res._Success)
            return;
        canWriteTenant = res.canWriteTenant;
        for (const row of res.rows) {
            row.scopeFmt = row.scope === 'user' ? 'Mine' : 'Organization';
            row.keyFmt = row.mem_key.replace(/_/g, ' ');
            row.updatedFmt = (typeof row.updated_at === 'number')
                    ? DateTimeUtils.formatDate(row.updated_at) : '';
        }
        grid.addRecords(res.rows);
    }

    grid.setOnSelectionChanged((rows) => {
        const row = rows.length === 1 ? rows[0] : null;
        $$('memories-edit').enable(mayTouch(row));
        $$('memories-delete').enable(mayTouch(row));
    });

    function openPopup(title, row) {
        $$('me-title').setValue(title);
        const scopeCtl = $$('me-scope').clear();
        scopeCtl.add('user', 'Just for me');
        if (canWriteTenant)
            scopeCtl.add('tenant', 'Everyone in my organization');
        $$('me-key').clear();
        $$('me-value').clear();
        if (row) {
            scopeCtl.setValue(row.scope);
            $$('me-key').setValue(row.keyFmt);
            $$('me-value').setValue(row.mem_value);
        } else
            scopeCtl.setValue('user');
        Utils.popup_open('memory-edit-popup', row ? 'me-value' : 'me-key');
    }

    async function save(id) {
        if ($$('me-key').isError('Key'))
            return;
        if ($$('me-value').isError('Value'))
            return;
        const data = {
            scope: $$('me-scope').getValue(),
            key: $$('me-key').getValue(),
            value: $$('me-value').getValue()
        };
        if (id)
            data.id = id;
        const res = await Server.call(WS, 'save', data);
        if (res._Success) {
            Utils.popup_close();
            updateGrid();
        }
    }

    $$('memories-new').onclick(() => {
        openPopup('New Memory', null);
        $$('me-ok').onclick(() => save(null));
        $$('me-cancel').onclick(() => Utils.popup_close());
    });

    $$('memories-edit').onclick(() => {
        const row = grid.getSelectedRow();
        if (!mayTouch(row))
            return;
        openPopup('Edit Memory', row);
        $$('me-ok').onclick(() => save(row.id));
        $$('me-cancel').onclick(() => Utils.popup_close());
    });

    $$('memories-delete').onclick(() => {
        const row = grid.getSelectedRow();
        if (!mayTouch(row))
            return;
        Utils.yesNo('Confirm', 'Forget "' + row.keyFmt + '"?', async () => {
            const res = await Server.call(WS, 'forget', {id: row.id});
            if (res._Success)
                updateGrid();
        });
    });

    updateGrid();

})();
