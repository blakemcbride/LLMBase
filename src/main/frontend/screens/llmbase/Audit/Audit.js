/* global $$, AGGrid, Server, DateTimeUtils */

'use strict';

(async function () {

    const WS = 'services/llmbase/Audit';

    const grid = new AGGrid('audit-grid', [
        {headerName: 'When', field: 'whenFmt', width: 18},
        {headerName: 'Actor', field: 'actor', width: 12},
        {headerName: 'Action', field: 'action', width: 18},
        {headerName: 'Target', field: 'targetFmt', width: 15},
        {headerName: 'Result', field: 'result_status', width: 10},
        {headerName: 'Details', field: 'args_summary', width: 27}
    ], 'id');
    grid.show();

    async function updateGrid() {
        grid.clear();
        const res = await Server.call(WS, 'recent', {
            actor: $$('audit-actor').getValue(),
            action: $$('audit-action').getValue()
        });
        if (res._Success) {
            for (const row of res.rows) {
                row.whenFmt = (typeof row.occurred_at === 'number')
                        ? DateTimeUtils.formatDate(row.occurred_at) : String(row.occurred_at || '');
                row.targetFmt = row.target_type ? row.target_type + ' ' + (row.target_id || '') : '';
            }
            grid.addRecords(res.rows);
        }
    }

    $$('audit-search').onclick(updateGrid);
    $$('audit-actor').onEnter(updateGrid);
    $$('audit-action').onEnter(updateGrid);

    updateGrid();

})();
