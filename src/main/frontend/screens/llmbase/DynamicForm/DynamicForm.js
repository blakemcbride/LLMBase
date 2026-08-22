/* global $$, AGGrid, Server, Router, Utils, DOMUtils */

'use strict';

/*
 * The GENERIC form renderer (LLMBase-Spec.md M4): one screen for every BUILT
 * entity, rendered entirely from the catalog (AppData.describeForm) — a grid,
 * an edit popup whose inputs are Kiss components chosen per field type, and a
 * relationship-assignment popup.  No per-entity frontend code exists anywhere;
 * "I like the fields in a different order" is a catalog change and a reload.
 *
 * NOTE on layering: this screen builds its inputs DYNAMICALLY (the fields are
 * data, not markup), which requires injecting generated Kiss tags and calling
 * Utils.rescan() — the documented mechanism for dynamically added controls.
 * The single DOMUtils.html() call below is that injection point, an approved
 * exception to the "only kiss/ uses DOMUtils" rule (same precedent as the
 * first incarnation's SafePanel renderer).  Values never enter the generated
 * HTML — they flow through component setValue/getValue — so untrusted data
 * cannot inject markup.
 */

(async function () {

    const formName = Router.params().form;
    const WS = 'services/llmbase/AppData';

    const desc = await Server.call(WS, 'describeForm', {form: formName});
    if (!desc._Success)
        return;
    const form = desc.form;
    const relationships = desc.relationships || [];
    const fields = form.fields;

    //  A SCOPED form ("I first select the client, then work with that client's
    //  projects"): its master selector sits on the screen, is the first thing the
    //  user picks, and filters the list.  Being implied for every record on the
    //  screen, it appears neither as a grid column nor in the add/edit popup.
    const scope = form.scope || null;
    const shownFields = scope ? fields.filter(f => f.name !== scope.name) : fields;

    //  The editor's first control: the first field the user can actually type in
    //  (datetime is display-only in v1).
    const firstEditable = shownFields.find(f => f.type !== 'datetime');

    $$('df-title-label').setValue(form.label);

    //  ------------------------------------------------------------- the grid

    function fmtDate(v) {
        if (!v)
            return '';
        const s = String(v);
        return s.length === 8 ? s.substring(4, 6) + '/' + s.substring(6, 8) + '/' + s.substring(0, 4) : s;
    }

    function fmtTime(v) {
        if (v === null  ||  v === undefined  ||  v === '')
            return '';
        const h = Math.floor(v / 100), m = v % 100;
        return h + ':' + String(m).padStart(2, '0');
    }

    const columns = [];
    for (const f of shownFields) {
        const col = {headerName: f.label, field: f.name, width: 40};
        if (f.encrypted)
            col.valueFormatter = () => '•••••';
        else if (f.type === 'boolean')
            col.valueFormatter = p => p.value === true ? 'Yes' : p.value === false ? 'No' : '';
        else if (f.type === 'date')
            col.valueFormatter = p => fmtDate(p.value);
        else if (f.type === 'time')
            col.valueFormatter = p => fmtTime(p.value);
        else if (f.type === 'money')
            col.valueFormatter = p => p.value === null || p.value === undefined ? ''
                    : Number(p.value).toFixed(2);
        else if (f.type === 'lookup') {
            const labels = {};
            for (const v of f.values || [])
                labels[v.value] = v.label;
            col.valueFormatter = p => labels[p.value] || p.value || '';
        } else if (f.type === 'reference')
            col.field = f.name + '_label';
        columns.push(col);
    }
    const grid = new AGGrid('df-grid', columns, 'id');
    grid.show();

    //  The selected parent of a scoped form, or null when nothing is selected yet.
    function scopeValue() {
        const v = scope ? $$('df-scope').getValue() : '';
        return v ? parseInt(v, 10) : null;
    }

    //  Selection-dependent controls: on a scoped form NOTHING works until a parent
    //  is chosen (row-dependent buttons stay off until a row is selected too).
    function setEnabled(on) {
        $$('df-new').enable(on);
        $$('df-search').enable(on);
        $$('df-search-go').enable(on);
        $$('df-edit').disable();
        $$('df-delete').disable();
        $$('df-assign').disable();
    }

    async function refresh() {
        grid.clear();
        const selected = scopeValue();
        if (scope  &&  !selected) {
            setEnabled(false);
            return;
        }
        setEnabled(true);
        const args = {entity: form.entity, search: $$('df-search').getValue()};
        if (scope) {
            args.scopeField = scope.name;
            args.scopeValue = selected;
        }
        const res = await Server.call(WS, 'list', args);
        if (res._Success)
            grid.addRecords(res.rows);
    }

    grid.setOnSelectionChanged(rows => {
        $$('df-edit').enable(rows.length === 1);
        $$('df-delete').enable(rows.length === 1);
        $$('df-assign').enable(rows.length === 1);
    });

    //  ------------------------------------------------------- the edit popup

    //  Build the popup's inputs once: one Kiss component per field, chosen by
    //  type.  Ids are engine-sanitized snake_case, safe to embed.
    function fieldInput(f) {
        const id = 'df-f-' + f.name;
        switch (f.type) {
            case 'longtext':
                return `<textbox-input id="${id}" style="width: 300px; height: 70px;"></textbox-input>`;
            case 'integer':
                return `<numeric-input id="${id}" style="width: 140px;"></numeric-input>`;
            case 'money':
                return `<numeric-input id="${id}" money style="width: 140px;"></numeric-input>`;
            case 'decimal':
                return `<numeric-input id="${id}" decimal-places="6" style="width: 160px;"></numeric-input>`;
            case 'date':
                return `<date-input id="${id}" style="width: 160px;"></date-input>`;
            case 'time':
                return `<time-input id="${id}" style="width: 120px;"></time-input>`;
            case 'boolean':
                return `<check-box id="${id}"></check-box>`;
            case 'lookup':
            case 'reference':
                return `<drop-down id="${id}" style="width: 300px;"></drop-down>`;
            case 'datetime':   //  display-only in v1 (LLMBase-Spec.md §5)
                return `<text-input id="${id}" disabled style="width: 200px;"></text-input>`;
            default:           //  text (encrypted or not)
                return `<text-input id="${id}" style="width: 300px;"></text-input>`;
        }
    }

    let html = '';
    for (const f of shownFields)
        html += `<div style="margin-top: 8px;">
                   <div class="df-label" style="display: inline-block; width: 160px; text-align: right; margin-right: 8px;">${f.label}:${f.required ? ' *' : ''}</div>
                   ${fieldInput(f)}
                 </div>`;
    DOMUtils.html('df-fields', html);
    Utils.rescan();   //  activate the injected Kiss tags

    //  Populate lookup and reference dropdowns.
    for (const f of shownFields) {
        if (f.type === 'lookup') {
            const ctl = $$('df-f-' + f.name).clear().add('', '(select)');
            for (const v of f.values || [])
                ctl.add(v.value, v.label);
        } else if (f.type === 'reference') {
            const res = await Server.call(WS, 'choices', {entity: f.refEntity});
            const ctl = $$('df-f-' + f.name).clear().add('', '(select)');
            if (res._Success)
                for (const c of res.choices)
                    ctl.add(String(c.id), c.label);
        }
    }

    let editingId = null;

    function openEditor(record) {
        editingId = record ? record.id : null;
        for (const f of shownFields) {
            const ctl = $$('df-f-' + f.name);
            const v = record ? record[f.name] : null;
            if (f.type === 'boolean')
                ctl.setValue(v === true);
            else if (f.type === 'reference')
                ctl.setValue(v === null || v === undefined ? '' : String(v));
            else if (v === null  ||  v === undefined)
                ctl.clear();
            else
                ctl.setValue(v);
        }
        Utils.popup_open('df-popup', firstEditable ? 'df-f-' + firstEditable.name : null);
    }

    $$('df-new').onclick(() => openEditor(null));

    async function editSelected() {
        const row = grid.getSelectedRow();
        if (!row)
            return;
        const res = await Server.call(WS, 'get', {entity: form.entity, id: row.id});
        if (res._Success)
            openEditor(res.record);
    }

    $$('df-edit').onclick(editSelected);
    grid.setOnRowDoubleClicked(editSelected);

    $$('df-ok').onclick(async () => {
        const values = {};
        for (const f of shownFields) {
            if (f.type === 'datetime')
                continue;   //  display-only in v1
            const ctl = $$('df-f-' + f.name);
            let v = ctl.getValue();
            if (f.type === 'boolean')
                v = v === true;
            else if (f.type === 'reference')
                v = v ? parseInt(v, 10) : '';
            if (f.required  &&  (v === ''  ||  v === null  ||  v === undefined)) {
                Utils.showMessage('Error', "'" + f.label + "' is required.");
                return;
            }
            values[f.name] = v === null || v === undefined ? '' : v;
        }
        //  A scoped form files every record under the selected parent.
        if (scope) {
            const selected = scopeValue();
            if (!selected) {
                Utils.showMessage('Error', 'Select a ' + scope.label + ' first.');
                return;
            }
            values[scope.name] = selected;
        }
        const data = {entity: form.entity, values: values};
        if (editingId)
            data.id = editingId;
        const res = await Server.call(WS, 'save', data);
        if (res._Success) {
            Utils.popup_close('df-popup');
            refresh();
        }
    });

    $$('df-cancel').onclick(() => Utils.popup_close('df-popup'));

    $$('df-delete').onclick(() => {
        const row = grid.getSelectedRow();
        if (!row)
            return;
        Utils.yesNo('Confirm', 'Delete this record?', async () => {
            const res = await Server.call(WS, 'del', {entity: form.entity, id: row.id});
            if (res._Success)
                refresh();
        });
    });

    //  --------------------------------------------------------- assignments

    //  v1: one Assign button for the entity's first relationship (the common
    //  case); additional relationships are reachable as more forms get built.
    const rel = relationships.length > 0 ? relationships[0] : null;
    if (rel) {
        $$('df-assign').setValue('Assign ' + rel.to);
        $$('df-assign').show(true);
    } else
        $$('df-assign').show(false);

    if (rel)
        $$('df-assign').onclick(async () => {
            const row = grid.getSelectedRow();
            if (!row)
                return;
            const choicesRes = await Server.call(WS, 'choices', {entity: rel.to});
            const currentRes = await Server.call(WS, 'junctionList',
                    {relationship: rel.name, fromId: row.id});
            if (!choicesRes._Success  ||  !currentRes._Success)
                return;
            const assigned = new Set((currentRes.rows || []).map(r => r.id));
            let boxes = '';
            for (const c of choicesRes.choices)
                boxes += `<div style="margin-top: 4px;"><check-box id="df-as-${c.id}"></check-box> ` +
                         `<text-label id="df-asl-${c.id}"></text-label></div>`;
            DOMUtils.html('df-assign-list', boxes);
            Utils.rescan();
            for (const c of choicesRes.choices) {
                $$('df-asl-' + c.id).setValue(c.label);
                $$('df-as-' + c.id).setValue(assigned.has(c.id));
            }
            Utils.popup_open('df-assign-popup', choicesRes.choices.length > 0
                    ? 'df-as-' + choicesRes.choices[0].id : null);

            $$('df-assign-ok').onclick(async () => {
                const toIds = [];
                for (const c of choicesRes.choices)
                    if ($$('df-as-' + c.id).getValue())
                        toIds.push(c.id);
                const res = await Server.call(WS, 'junctionSet',
                        {relationship: rel.name, fromId: row.id, toIds: toIds});
                if (res._Success)
                    Utils.popup_close('df-assign-popup');
            });
            $$('df-assign-cancel').onclick(() => Utils.popup_close('df-assign-popup'));
        });

    //  ------------------------------------------------------- the master selector

    if (scope) {
        $$('df-scope-label').setValue(scope.label + ':');
        const res = await Server.call(WS, 'choices', {entity: scope.refEntity});
        const ctl = $$('df-scope').clear().add('', '(select)');
        if (res._Success)
            for (const c of res.choices)
                ctl.add(String(c.id), c.label);
        $$('df-scope').onChange(refresh);
        DOMUtils.show('df-scope-bar');
    }

    //  ---------------------------------------------------------------- wire

    $$('df-search-go').onclick(refresh);
    $$('df-search').onEnter(refresh);
    await refresh();

    //  The screen's first control: the parent selector when the form is scoped
    //  (nothing else works until it is chosen), otherwise the search box.
    $$(scope ? 'df-scope' : 'df-search').focus();

})();
