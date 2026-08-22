/* global $$, Server, Utils */

'use strict';

(function () {

    const WS = 'services/llmbase/Security';

    function clearFields() {
        $$('cp-current').clear();
        $$('cp-new').clear();
        $$('cp-confirm').clear();
    }

    $$('cp-save').onclick(async () => {
        if ($$('cp-current').isError('Current password'))
            return;
        if ($$('cp-new').isError('New password'))
            return;
        if ($$('cp-confirm').isError('Confirm new password'))
            return;
        if ($$('cp-new').getValue() !== $$('cp-confirm').getValue()) {
            Utils.showMessage('Error', 'The new passwords do not match.');
            $$('cp-confirm').focus();
            return;
        }
        const res = await Server.call(WS, 'changeMyPassword', {
            currentPassword: $$('cp-current').getValue(),
            newPassword: $$('cp-new').getValue()
        });
        if (res._Success && res.ok) {
            clearFields();
            Utils.showMessage('Success', 'Your password has been changed.');
        } else if (res._Success) {
            Utils.showMessage('Error', res.message || 'Password change failed.');
            $$('cp-current').focus();
        }
        //  A transport failure is surfaced by Server.call itself.
    });

})();
