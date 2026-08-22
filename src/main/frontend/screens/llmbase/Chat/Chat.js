/* global $$, AGGrid, Server, Router, Utils */

'use strict';

(async function () {

    const evidenceGrid = new AGGrid('chat-evidence-grid', [
        {headerName: 'Type', field: 'type', width: 25},
        {headerName: 'Id', field: 'id', width: 15},
        {headerName: 'Summary', field: 'summary', width: 60}
    ], 'key');
    evidenceGrid.show();

    $$('chat-transcript').readOnly();
    $$('chat-apply').hide();
    $$('chat-discard').hide();

    //  Build mode is an administrator's tool; others use the assistant.
    const perms = Utils.getData('llmbasePermissions') || [];
    const canBuild = perms.includes('llmbase.admin');
    if (!canBuild) {
        $$('chat-build-mode').hide();
        $$('chat-build-mode-label').hide();
    }

    //  ------------------------------------------------------- dialogue history

    //  Use mode and Build mode are SEPARATE dialogues, each with its own
    //  transcript: a question about the application's records and an instruction
    //  changing what the application IS are different conversations, and mixing
    //  them in one transcript would misrepresent both.  Both survive leaving this
    //  screen and coming back — Utils.saveData is backed by AppState, so they also
    //  survive a reload (per tab).  Only durable history is kept: the transcript,
    //  the Use-mode server conversation id (so the turns the agent replays stay in
    //  step with what is on screen), and the Use-mode evidence.
    const HISTORY_KEY = 'llmbaseChatHistory';

    function newHistory() {
        return {transcript: '', conversationId: null, evidence: [], planWasPending: false};
    }

    const saved = Utils.getData(HISTORY_KEY) || {};
    const history = {
        use: Object.assign(newHistory(), saved.use),
        build: Object.assign(newHistory(), saved.build)
    };
    //  The selected mode is restored with the histories, so the screen comes back
    //  showing the dialogue it was left showing.
    let buildMode = canBuild  &&  !!saved.buildMode;
    //  The compiled-but-unapplied Build-mode plan awaiting Apply/Discard.  In
    //  memory only: an unapplied plan is not history, and the catalog it was
    //  compiled against can change while the user is on another screen.
    let pendingPlan = null;

    function current() {
        return buildMode ? history.build : history.use;
    }

    function save() {
        Utils.saveData(HISTORY_KEY, {use: history.use, build: history.build, buildMode: buildMode});
    }

    function showTranscript() {
        $$('chat-transcript').setValue(current().transcript);
    }

    //  Evidence belongs to the answer that produced it, so it follows the
    //  transcript being shown (Build mode produces none).
    function showEvidence() {
        evidenceGrid.clear();
        evidenceGrid.addRecords(current().evidence || []);
    }

    //  Append to a specific dialogue — the mode can be switched while a call is in
    //  flight, and a reply must always land in the transcript that asked for it.
    function appendTo(h, who, text) {
        h.transcript += (h.transcript ? '\n\n' : '') + who + ': ' + text;
        save();
        if (h === current())
            showTranscript();
    }

    function append(who, text) {
        appendTo(current(), who, text);
    }

    function setMode(on) {
        buildMode = canBuild  &&  !!on;
        //  The pending plan is Build mode's; keep it, but only offer Apply/Discard
        //  while the dialogue that produced it is showing.
        showPlanButtons(buildMode  &&  pendingPlan !== null);
        save();
        showTranscript();
        showEvidence();
        $$('chat-input').focus();
    }

    function clearHistory() {
        const h = current();
        h.transcript = '';
        h.evidence = [];
        //  Dropping the id starts a NEW server-side conversation on the next
        //  message, so the turns the agent replays match the now-empty transcript
        //  (the old turns remain in llm_conversation_turn as the audit trail).
        h.conversationId = null;
        h.planWasPending = false;
        if (buildMode) {
            pendingPlan = null;
            showPlanButtons(false);
        }
        save();
        showTranscript();
        showEvidence();
        $$('chat-input').focus();
    }

    function showPlanButtons(show) {
        if (show) {
            $$('chat-apply').show();
            $$('chat-discard').show();
        } else {
            $$('chat-apply').hide();
            $$('chat-discard').hide();
        }
    }

    async function llmSetupRequired(res) {
        if (!res.llmSetupRequired)
            return false;
        //  No valid LLM for this tenant: send an administrator to the settings
        //  screen; anyone else can only be told.
        if (canBuild) {
            await Utils.showMessage('LLM Setup Required', res.message
                    + '  Taking you to the LLM Settings screen.');
            Router.go('/llmbase/llm-settings');
        } else
            Utils.showMessage('LLM Setup Required', res.message
                    + '  Please contact your administrator.');
        return true;
    }

    //  ------------------------------------------------------------ Use mode

    async function sendUse(message) {
        const h = history.use;
        const data = {message: message};
        if (h.conversationId)
            data.conversationId = h.conversationId;
        Utils.waitMessage('Thinking...');
        const res = await Server.call('services/llmbase/Agent', 'ask', data)
                .finally(() => Utils.waitMessageEnd());
        if (!res._Success  ||  await llmSetupRequired(res))
            return;
        const r = res.response;
        if (r.conversation_id)
            h.conversationId = r.conversation_id;
        let text = r.answer;
        if (r.missing_information  &&  r.missing_information.length > 0)
            text += '\nMissing: ' + r.missing_information.join('; ');
        if (r.assumptions  &&  r.assumptions.length > 0)
            text += '\n(Assumed: ' + r.assumptions.join('; ') + ')';
        appendTo(h, 'System', text);

        const evidence = r.evidence || [];
        evidence.forEach((e, idx) => {
            e.key = idx + '-' + e.type + '-' + e.id;
        });
        h.evidence = evidence;
        save();
        if (h === current())
            showEvidence();
    }

    //  ----------------------------------------------------------- Build mode

    async function sendBuild(instruction) {
        const h = history.build;
        pendingPlan = null;
        h.planWasPending = false;
        showPlanButtons(false);
        Utils.waitMessage('Compiling...');
        const res = await Server.call('services/llmbase/AppBuild', 'propose',
                {instruction: instruction})
                .finally(() => Utils.waitMessageEnd());
        if (!res._Success  ||  await llmSetupRequired(res))
            return;
        if (!res.ok) {
            appendTo(h, 'Builder', 'I cannot apply that:\n- ' + (res.problems || []).join('\n- '));
            return;
        }
        pendingPlan = {instruction: instruction, ops: res.ops, destructive: res.destructive || []};
        h.planWasPending = true;
        //  The numbered lines are DERIVED from the ops (deterministic), so what
        //  the user confirms is exactly what will run.
        let text = 'PLAN: ' + res.summary;
        (res.plan || []).forEach((line, i) => {
            text += '\n  ' + (i + 1) + '. ' + line;
        });
        if (pendingPlan.destructive.length > 0)
            text += '\n*** THIS PLAN DESTROYS DATA: ' + pendingPlan.destructive.join(', ') + ' ***';
        text += '\nPress Apply to make it so, or Discard.';
        appendTo(h, 'Builder', text);
        showPlanButtons(buildMode);
    }

    async function applyPlan() {
        if (!pendingPlan)
            return;
        const h = history.build;
        const plan = pendingPlan;
        pendingPlan = null;
        h.planWasPending = false;
        showPlanButtons(false);
        Utils.waitMessage('Applying...');
        const res = await Server.call('services/llmbase/AppBuild', 'applyInstruction',
                {instruction: plan.instruction, ops: plan.ops})
                .finally(() => Utils.waitMessageEnd());
        if (!res._Success)
            return;
        if (!res.ok) {
            appendTo(h, 'Builder', 'Applying failed:\n- ' + (res.problems || []).join('\n- '));
            return;
        }
        let note = 'Applied (build #' + res.seq + ').';
        const opsText = JSON.stringify(plan.ops);
        if (opsText.indexOf('add_nav_item') >= 0)
            note += '  Reload the page to see the new navigation button.';
        else if (opsText.indexOf('define_form') >= 0)
            //  A form with no button is easy to lose track of (observed live).
            note += '  The form has NO navigation button yet — say "Add a button '
                    + 'to get to the form" to put it on the left, or in Use mode '
                    + 'say "Edit <records>" to open it.';
        appendTo(h, 'Builder', note);
    }

    $$('chat-apply').onclick(() => {
        if (!pendingPlan)
            return;
        if (pendingPlan.destructive.length > 0) {
            //  Destructive plans require typing the (first) target's name.
            $$('chat-destroy-list').setValue('Destroys: ' + pendingPlan.destructive.join(', '));
            $$('chat-destroy-target').setValue(pendingPlan.destructive[0]);
            $$('chat-destroy-input').clear();
            Utils.popup_open('chat-destroy-popup', 'chat-destroy-input');
        } else
            applyPlan();
    });

    $$('chat-destroy-ok').onclick(() => {
        if (!pendingPlan)
            return;
        if ($$('chat-destroy-input').getValue().trim() !== pendingPlan.destructive[0]) {
            Utils.showMessage('Not confirmed', 'The name you typed does not match.');
            return;
        }
        Utils.popup_close('chat-destroy-popup');
        applyPlan();
    });

    $$('chat-destroy-cancel').onclick(() => {
        Utils.popup_close('chat-destroy-popup');
    });

    $$('chat-discard').onclick(() => {
        pendingPlan = null;
        history.build.planWasPending = false;
        showPlanButtons(false);
        appendTo(history.build, 'Builder', 'Plan discarded.');
    });

    //  ----------------------------------------------------------------- send

    async function send() {
        if ($$('chat-input').isError('Message'))
            return;
        const message = $$('chat-input').getValue();
        $$('chat-input').clear().focus();
        append('You', message);
        if (buildMode)
            await sendBuild(message);
        else
            await sendUse(message);
    }

    evidenceGrid.setOnRowDoubleClicked(() => {
        const row = evidenceGrid.getSelectedRow();
        if (!row)
            return;
        //  Open the most specific screen the row can name.  Never do nothing silently.
        if (row.type === 'memory') {
            Router.go('/llmbase/memories');
            return;
        }
        if ((row.type === 'record'  ||  row.type === 'form')  &&  row.form) {
            Router.go('/llmbase/app/' + row.form);
            return;
        }
        const explanations = {
            system: 'This is the built-in system documentation the answer was based on; '
                    + 'there is nothing to open.'
        };
        Utils.showMessage('Evidence', explanations[row.type]
                || 'This evidence is not linked to a screen.');
    });

    $$('chat-clear').onclick(() => {
        if (!current().transcript) {
            $$('chat-input').focus();
            return;
        }
        Utils.yesNo('Clear History', 'Clear the ' + (buildMode ? 'Build' : 'Use')
                + '-mode conversation?  This cannot be undone.', clearHistory);
    });

    $$('chat-build-mode').setValue(buildMode);
    $$('chat-build-mode').onChange(setMode);

    //  A plan compiled but never applied does not survive leaving the screen, yet
    //  the restored transcript still ends with "Press Apply" — say so plainly
    //  rather than leave the user pressing a button that is not there.
    if (history.build.planWasPending) {
        history.build.planWasPending = false;
        appendTo(history.build, 'Builder', 'The plan above was never applied and is no '
                + 'longer pending — send the instruction again to rebuild it.');
    }

    showTranscript();
    showEvidence();

    //  The input is a text area (multi-line), so Enter makes a new line;
    //  sending is the button.
    $$('chat-send').onclick(send);
    $$('chat-input').focus();

})();
