// Cross-tenant isolation at the HTTP level: two real sessions (demo and the
// administration tenant), one entity built in demo — the other session cannot
// see or touch it through any endpoint.  The tenant comes from the SESSION
// (server-side UserData → connection preparer), never from the request body,
// so there is nothing a client could send to reach another tenant.

const { test, expect } = require('@playwright/test');

const BACKEND = 'http://localhost:8101/rest';

async function post(request, data) {
  const res = await request.post(BACKEND, { data: data });
  return await res.json();
}

async function apiLogin(request, company) {
  const json = await post(request, {_uuid: '', _method: 'Login', _class: '', _package: '',
      company: company, username: 'kiss', password: 'password'});
  expect(json._Success).toBe(true);
  return json.uuid;
}

function call(uuid, klass, method, data) {
  return Object.assign({_uuid: uuid, _method: method, _class: klass, _package: ''}, data || {});
}

function lettersSuffix() {
  return Date.now().toString().split('').map(d => 'abcdefghij'[Number(d)]).join('').slice(-8);
}

test.describe('tenant isolation (HTTP)', () => {

  test('another tenant cannot see or change a built entity or its records', async ({ request }) => {
    const entity = 'iso' + lettersSuffix();
    const demo = await apiLogin(request, 'demo');
    const admin = await apiLogin(request, 'admin');

    //  Build + a record with an encrypted field, in demo.
    let r = await post(request, call(demo, 'services/llmbase/AppBuild', 'applyInstruction', {
      instruction: 'Isolation probe entity.',
      ops: [{op: 'define_entity', name: entity, fields: [
        {name: 'name', type: 'text', required: true},
        {name: 'code', type: 'text', encrypted: true}
      ]}]
    }));
    expect(r.ok).toBe(true);
    r = await post(request, call(demo, 'services/llmbase/AppData', 'save', {
      entity: entity, values: {name: 'Demo Only', code: 'DEMO-SECRET'}}));
    expect(r._Success).toBe(true);
    const recordId = r.id;

    //  The OTHER tenant's session: same endpoints, same payloads — nothing resolves.
    //  (The request body carries no tenant; the session decides, server-side.)
    r = await post(request, call(admin, 'services/llmbase/AppData', 'list', {entity: entity}));
    expect(r._Success).toBe(false);
    expect(r._ErrorMessage || '').toContain('Unknown entity');

    r = await post(request, call(admin, 'services/llmbase/AppData', 'get',
        {entity: entity, id: recordId}));
    expect(r._Success).toBe(false);

    r = await post(request, call(admin, 'services/llmbase/AppData', 'save',
        {entity: entity, id: recordId, values: {name: 'Hijacked'}}));
    expect(r._Success).toBe(false);

    r = await post(request, call(admin, 'services/llmbase/AppData', 'del',
        {entity: entity, id: recordId}));
    expect(r._Success).toBe(false);

    //  Nor does the other tenant's catalog/nav/build log mention it.
    r = await post(request, call(admin, 'services/llmbase/AppData', 'nav'));
    expect(JSON.stringify(r.nav || [])).not.toContain(entity);
    r = await post(request, call(admin, 'services/llmbase/AppBuild', 'log'));
    expect(JSON.stringify(r.rows || [])).not.toContain(entity);
    r = await post(request, call(admin, 'services/llmbase/AppBuild', 'exportScript'));
    expect(JSON.stringify(r.script || {})).not.toContain(entity);

    //  The record is untouched in demo.
    r = await post(request, call(demo, 'services/llmbase/AppData', 'get',
        {entity: entity, id: recordId}));
    expect(r._Success).toBe(true);
    expect(r.record.name).toBe('Demo Only');
    expect(r.record.code).toBe('DEMO-SECRET');

    //  Tidy demo.
    await post(request, call(demo, 'services/llmbase/AppBuild', 'applyInstruction', {
      instruction: 'Isolation probe cleanup.',
      ops: [{op: 'remove_entity', name: entity}]
    }));
  });

});
