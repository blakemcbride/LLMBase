/* global $$, AGGrid, Server */

'use strict';

(async function () {

    const WS = 'services/llmbase/Observability';

    const llmGrid = new AGGrid('obs-llm-grid', [
        {headerName: 'Operation', field: 'operation', width: 34},
        {headerName: 'Provider', field: 'provider', width: 18},
        {headerName: 'Calls', field: 'calls', width: 14},
        {headerName: 'Errors', field: 'errors', width: 14},
        {headerName: 'Avg ms', field: 'avgMs', width: 16}
    ], 'operation');
    llmGrid.show();

    const toolsGrid = new AGGrid('obs-tools-grid', [
        {headerName: 'Tool', field: 'tool', width: 46},
        {headerName: 'OK', field: 'ok', width: 14},
        {headerName: 'Errors', field: 'error', width: 16},
        {headerName: 'Denied', field: 'denied', width: 16}
    ], 'tool');
    toolsGrid.show();

    const safetyGrid = new AGGrid('obs-safety-grid', [
        {headerName: 'Check', field: 'item', width: 34},
        {headerName: 'Status', field: 'status', width: 12},
        {headerName: 'Detail', field: 'detail', width: 54}
    ], 'item');
    safetyGrid.show();

    async function refresh() {
        llmGrid.clear();
        toolsGrid.clear();
        const snap = await Server.call(WS, 'snapshot');
        if (snap._Success) {
            llmGrid.addRecords(snap.llm);
            toolsGrid.addRecords(snap.tools);
            $$('obs-summary').setValue(
                    'Retrieval searches: ' + snap.retrieval.searches +
                    '   Memory hits: ' + snap.retrieval.memoryHits);
        }
        safetyGrid.clear();
        const safety = await Server.call('services/llmbase/Health', 'safetyCheck');
        if (safety._Success)
            safetyGrid.addRecords(safety.items);
    }

    $$('obs-refresh').onclick(refresh);
    refresh();

})();
