/* global $$, Server, Utils */

'use strict';

(async function () {

    const WS = 'services/llmbase/LlmSettings';
    const CLOUD = ['openai', 'anthropic', 'openrouter'];

    function fillProviders() {
        const p = $$('lls-provider');
        p.clear();
        p.add('', '(select)');
        p.add('ollama', 'Ollama (local server)');
        p.add('openai', 'OpenAI');
        p.add('anthropic', 'Anthropic (Claude)');
        p.add('openrouter', 'OpenRouter');
        p.add('mock', 'None / offline (deterministic mock)');

        const e = $$('lls-emb-provider');
        e.clear();
        e.add('', '(select)');
        e.add('ollama', 'Ollama (local server)');
        e.add('openai', 'OpenAI');
        e.add('mock', 'None / offline (deterministic mock)');
    }

    //  Show only the input fields the selected providers use.  The consent checkbox
    //  and both Test buttons stay visible at all times — hiding whole controls made
    //  the screen confusing; validation reports anything that doesn't apply.
    function adjustVisibility() {
        const p = $$('lls-provider').getValue();
        const cloud = CLOUD.includes(p);
        const showField = (id, show) => {
            if (show) {
                $$(id).show();
                $$(id + '-label').show();
            } else {
                $$(id).hide();
                $$(id + '-label').hide();
            }
        };
        showField('lls-model', p !== ''  &&  p !== 'mock');
        showField('lls-server-url', p === 'ollama');
        showField('lls-api-key', cloud);
        $$('lls-api-key-hint').show(cloud);

        const ep = $$('lls-emb-provider').getValue();
        showField('lls-emb-model', ep !== ''  &&  ep !== 'mock');
        showField('lls-emb-url', ep === 'ollama');
        showField('lls-emb-key', ep === 'openai');
        $$('lls-emb-key-hint').show(ep === 'openai');
    }

    function gatherSettings() {
        const data = {
            provider: $$('lls-provider').getValue(),
            model: $$('lls-model').getValue(),
            serverUrl: $$('lls-server-url').getValue(),
            apiKey: $$('lls-api-key').getValue(),          // blank keeps the saved key
            externalAllowed: $$('lls-external').getValue(),
            embeddingProvider: $$('lls-emb-provider').getValue(),
            embeddingModel: $$('lls-emb-model').getValue(),
            embeddingUrl: $$('lls-emb-url').getValue(),
            embeddingApiKey: $$('lls-emb-key').getValue()  // blank keeps the saved key
        };
        //  numeric-input returns 0 when blank; 0 means "use the system default" here,
        //  sent by omission so the server stores null.
        const timeout = $$('lls-timeout').getValue();
        if (timeout)
            data.timeoutSeconds = timeout;
        const maxTokens = $$('lls-max-tokens').getValue();
        if (maxTokens)
            data.maxTokens = maxTokens;
        const temperature = $$('lls-temperature').getValue();
        if (temperature)
            data.temperature = temperature;
        return data;
    }

    async function load() {
        const res = await Server.call(WS, 'getSettings');
        if (!res._Success)
            return;
        $$('lls-provider').setValue(res.provider || '');
        $$('lls-model').setValue(res.model || '');
        $$('lls-server-url').setValue(res.serverUrl || '');
        $$('lls-api-key').clear();
        $$('lls-api-key-hint').setValue(res.apiKeySet ? '(a key is saved; blank keeps it)' : '');
        if (res.timeoutSeconds)
            $$('lls-timeout').setValue(res.timeoutSeconds);
        if (res.maxTokens)
            $$('lls-max-tokens').setValue(res.maxTokens);
        if (res.temperature !== null  &&  res.temperature !== undefined)
            $$('lls-temperature').setValue(res.temperature);
        $$('lls-external').setValue(!!res.externalAllowed);
        $$('lls-emb-provider').setValue(res.embeddingProvider || '');
        $$('lls-emb-model').setValue(res.embeddingModel || '');
        $$('lls-emb-url').setValue(res.embeddingUrl || '');
        $$('lls-emb-key').clear();
        $$('lls-emb-key-hint').setValue(res.embeddingApiKeySet ? '(a key is saved; blank keeps it)' : '');
        adjustVisibility();
    }

    fillProviders();
    $$('lls-provider').onChange(adjustVisibility);
    $$('lls-emb-provider').onChange(adjustVisibility);

    $$('lls-test').onclick(async () => {
        $$('lls-test').disable();
        try {
            Utils.waitMessage('Thinking...');
            const res = await Server.call(WS, 'testSettings', gatherSettings())
                    .finally(() => Utils.waitMessageEnd());
            if (res._Success  &&  res.ok)
                Utils.showMessage('Success', 'The provider answered — this configuration works.');
            else if (res._Success)
                Utils.showMessage('Test Failed', res.message || 'The provider did not answer.');
        } finally {
            $$('lls-test').enable();
        }
    });

    $$('lls-emb-test').onclick(async () => {
        $$('lls-emb-test').disable();
        try {
            Utils.waitMessage('Thinking...');
            const res = await Server.call(WS, 'testEmbeddingSettings', gatherSettings())
                    .finally(() => Utils.waitMessageEnd());
            if (res._Success  &&  res.ok)
                Utils.showMessage('Success', 'The embeddings provider answered — '
                        + res.dimension + '-dimensional embeddings.  This configuration works.');
            else if (res._Success)
                Utils.showMessage('Test Failed', res.message || 'The embeddings provider did not answer.');
        } finally {
            $$('lls-emb-test').enable();
        }
    });

    $$('lls-emb-reindex').onclick(() => {
        Utils.yesNo('Reindex Memories',
                'Re-embed every stored memory with the saved embeddings provider?  '
                + 'Do this after enabling vector search with existing memories, or after '
                + 'changing the embeddings model.  It may take a while.', async () => {
            $$('lls-emb-reindex').disable();
            try {
                Utils.waitMessage('Thinking...');
                const res = await Server.call(WS, 'reindexEmbeddings')
                        .finally(() => Utils.waitMessageEnd());
                if (res._Success  &&  res.ok)
                    Utils.showMessage('Success', res.memoryCount + ' memor(ies) re-embedded.');
                else if (res._Success)
                    Utils.showMessage('Reindex Failed', res.message || 'The reindex did not run.');
            } finally {
                $$('lls-emb-reindex').enable();
            }
        });
    });

    $$('lls-save').onclick(async () => {
        if ($$('lls-provider').isError('Provider'))
            return;
        const res = await Server.call(WS, 'saveSettings', gatherSettings());
        if (!res._Success)
            return;
        if (res.saved) {
            Utils.showMessage('Saved', 'The LLM settings have been saved and are now in effect.');
            load();
        } else
            Utils.showMessage('Not Saved', (res.problems || []).join('\n'));
    });

    await load();

})();
