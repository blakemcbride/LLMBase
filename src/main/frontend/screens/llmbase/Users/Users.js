/* global $$, AGGrid, Server, Utils */

'use strict';

(async function () {

    const WS = 'services/llmbase/UserAdmin';

    const grid = new AGGrid('users-grid', [
        {headerName: 'User Name', field: 'userName', width: 40},
        {headerName: 'Active', field: 'userActive', width: 20},
        {headerName: 'Roles', field: 'rolesFmt', width: 40}
    ], 'id');
    grid.show();

    let availableRoles = [];

    async function updateGrid() {
        grid.clear();
        $$('users-edit').disable();
        $$('users-delete').disable();
        const res = await Server.call(WS, 'list');
        if (res._Success) {
            availableRoles = res.availableRoles;
            for (const row of res.rows)
                row.rolesFmt = row.roles.join(', ');
            grid.addRecords(res.rows);
        }
    }

    grid.setOnSelectionChanged((rows) => {
        $$('users-edit').enable(rows.length === 1);
        $$('users-delete').enable(rows.length === 1);
    });

    function openPopup(title, row) {
        $$('ue-title').setValue(title);
        $$('ue-username').clear();
        $$('ue-password').clear();
        $$('ue-password2').clear();
        const activeCtl = $$('ue-active').clear();
        activeCtl.add('Y', 'Yes').add('N', 'No');
        const roleCtl = $$('ue-role').clear().add('', '(select)');
        for (const r of availableRoles)
            roleCtl.add(r, r);
        if (row) {
            $$('ue-username').setValue(row.userName).disable();
            activeCtl.setValue(row.userActive);
            if (row.roles.length > 0)
                roleCtl.setValue(row.roles[0]);
        } else {
            $$('ue-username').enable();
            activeCtl.setValue('Y');
        }
        Utils.popup_open('user-edit-popup', row ? 'ue-password' : 'ue-username');
    }

    //  The password (when supplied) must be entered identically in both fields.
    function passwordsMatch() {
        if ($$('ue-password').getValue() !== $$('ue-password2').getValue()) {
            Utils.showMessage('Error', 'The passwords do not match.');
            return false;
        }
        return true;
    }

    $$('users-new').onclick(() => {
        openPopup('New User', null);
        $$('ue-ok').onclick(async () => {
            if ($$('ue-username').isError('User name'))
                return;
            if ($$('ue-password').isError('Password'))
                return;
            if (!passwordsMatch())
                return;
            if ($$('ue-role').isError('Role'))
                return;
            const res = await Server.call(WS, 'create', {
                userName: $$('ue-username').getValue(),
                password: $$('ue-password').getValue(),
                active: $$('ue-active').getValue() === 'Y',
                roles: [$$('ue-role').getValue()]
            });
            if (res._Success) {
                Utils.popup_close();
                updateGrid();
            }
        });
        $$('ue-cancel').onclick(() => Utils.popup_close());
    });

    $$('users-edit').onclick(() => {
        const row = grid.getSelectedRow();
        if (!row)
            return;
        openPopup('Edit User', row);
        $$('ue-ok').onclick(async () => {
            if ($$('ue-role').isError('Role'))
                return;
            if (!passwordsMatch())
                return;
            const res = await Server.call(WS, 'update', {
                id: row.id,
                active: $$('ue-active').getValue() === 'Y',
                password: $$('ue-password').getValue(),   // empty = unchanged
                roles: [$$('ue-role').getValue()]
            });
            if (res._Success) {
                Utils.popup_close();
                updateGrid();
            }
        });
        $$('ue-cancel').onclick(() => Utils.popup_close());
    });

    $$('users-delete').onclick(() => {
        const row = grid.getSelectedRow();
        if (!row)
            return;
        Utils.yesNo('Confirm', 'Delete user "' + row.userName + '"?', async () => {
            const res = await Server.call(WS, 'delete', {id: row.id});
            if (res._Success)
                updateGrid();
        });
    });

    updateGrid();

})();
