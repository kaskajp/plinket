import assert from 'node:assert/strict';
import { createHash, randomUUID } from 'node:crypto';
import { once } from 'node:events';
import test from 'node:test';
import { createRelayServer } from './server.mjs';
import { GitHubRelay } from './github.mjs';

function report(overrides = {}) {
  return {
    id: randomUUID(), title: 'Playback stops', details: 'It stops after one song.',
    appVersion: '1.1.0 (2)', platform: 'iOS', osVersion: '27.2', locale: 'en-US',
    screenshots: [], ...overrides,
  };
}
const jpeg = Buffer.from([0xff, 0xd8, 0xff, 0xd9]);

async function serverFixture(t, options = {}) {
  const reports = [];
  const server = createRelayServer({ relay: { submit: async value => { reports.push(value); } }, ...options });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  t.after(() => new Promise(resolve => server.close(resolve)));
  const base = `http://127.0.0.1:${server.address().port}`;
  return {
    reports,
    send: (body, init = {}) => fetch(`${base}/report`, {
      method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body), ...init,
    }),
  };
}

function githubFixture() {
  const repository = 'owner/inbox';
  const repo = { full_name: repository, private: true, visibility: 'private', has_issues: true, archived: false, disabled: false };
  const issues = [];
  const release = { id: 8, tag_name: 'plinket-screenshots', draft: false, prerelease: true, assets: [] };
  const uploads = [];
  const state = { repo, issues, release, uploads, attempts: 0 };
  const fetcher = async (url, init) => {
    const { origin, pathname, searchParams } = new URL(url);
    assert.equal(init.redirect, 'error');
    assert.equal(init.headers.Authorization, 'Bearer server-only-key');
    const base = '/repos/' + repository;
    if (origin === 'https://uploads.github.com') {
      assert.equal(pathname, base + '/releases/8/assets');
      assert.equal(init.headers['Content-Type'], 'image/jpeg');
      uploads.push(init.body);
      if (uploads.length === state.failUpload) return new Response(null, { status: 503 });
      const asset = {
        name: searchParams.get('name'), state: 'uploaded', size: init.body.length,
        digest: 'sha256:' + createHash('sha256').update(init.body).digest('hex'),
      };
      release.assets.push(asset);
      return Response.json(asset);
    }
    assert.equal(origin, 'https://api.github.com');
    if (pathname === base) return Response.json(repo);
    if (pathname === base + '/releases/tags/plinket-screenshots') return Response.json(release);
    assert.equal(pathname, base + '/issues');
    if (init.method === 'GET') {
      assert.equal(searchParams.get('state'), 'all');
      const count = Number(searchParams.get('per_page'));
      const end = Number(searchParams.get('page')) * count;
      return Response.json(issues.slice(end - count, end));
    }
    state.attempts++;
    if (state.rejectIssue) return new Response(null, { status: 403 });
    const issue = { number: issues.length + 1, ...JSON.parse(init.body) };
    issues.push(issue);
    if (state.loseResponse) throw new Error('Connection lost after write');
    return Response.json(issue, { status: 201 });
  };
  state.config = { repository, token: 'server-only-key', fetcher };
  state.relay = new GitHubRelay(state.config);
  return state;
}

test('accepts an app report and decodes its screenshot', async t => {
  const fixture = await serverFixture(t);
  const input = report({ screenshots: [jpeg.toString('base64')], repository: 'attacker/inbox', token: 'attacker-key' });
  const response = await fixture.send(input);
  assert.equal(response.status, 201);
  assert.deepEqual(await response.json(), { id: input.id });
  assert.deepEqual(fixture.reports[0].screenshots, [jpeg]);
  assert.equal(fixture.reports[0].repository, undefined);
  assert.equal(fixture.reports[0].token, undefined);
});

test('accepts Android reports and preserves their platform', async t => {
  const fixture = await serverFixture(t);
  const response = await fixture.send(report({ platform: 'Android' }));
  assert.equal(response.status, 201);
  assert.equal(fixture.reports[0].platform, 'Android');
});

test('rejects malformed, empty, excessive and non-image payloads before calling GitHub', async t => {
  const fixture = await serverFixture(t, { trustProxy: true });
  const cases = [null, report({ platform: 'Other' }), report({ title: '  ' }), report({ details: '' }), report({ title: 'x'.repeat(201) }),
    report({ screenshots: Array(4).fill(jpeg.toString('base64')) }),
    report({ screenshots: [Buffer.from('not an image').toString('base64')] }),
    report({ screenshots: ['!!!!'] }), report({ id: 'other-issue' }, report({ id: [randomUUID()] })), report({ screenshots: [{}] })];
  for (const [index, input] of cases.entries()) {
    const response = await fixture.send(input, { headers: { 'Content-Type': 'application/json', 'X-Forwarded-For': `test-${index}` } });
    assert.equal(response.status, 400);
  }
  assert.equal(fixture.reports.length, 0);
});

test('enforces screenshot and request body byte limits', async t => {
  const fixture = await serverFixture(t);
  const tooLarge = Buffer.alloc(2 * 1024 * 1024 + 1).toString('base64');
  assert.equal((await fixture.send(report({ screenshots: [tooLarge] }))).status, 400);
  assert.equal((await fixture.send(report({ details: 'x'.repeat(9 * 1024 * 1024) }))).status, 413);
  assert.equal(fixture.reports.length, 0);
});

test('rate limits clients, ignores untrusted forwarded headers, and expires counters', async t => {
  let time = 0;
  const fixture = await serverFixture(t, { now: () => time });
  for (let i = 0; i < 5; i++) {
    assert.equal((await fixture.send(report(), { headers: { 'Content-Type': 'application/json', 'X-Forwarded-For': `spoof-${i}` } })).status, 201);
  }
  const limited = await fixture.send(report());
  assert.equal(limited.status, 429);
  assert.equal(limited.headers.get('Retry-After'), '600');
  time += 600_000;
  assert.equal((await fixture.send(report())).status, 201);
});

test('upstream errors never acknowledge receipt or expose upstream details', async t => {
  const messages = [];
  const fixture = await serverFixture(t, {
    relay: { submit: async () => { throw new Error('secret-api-key'); } },
    logger: { error: message => messages.push(message) },
  });
  const response = await fixture.send(report());
  assert.equal(response.status, 502);
  assert.doesNotMatch(await response.text(), /secret/);
  assert.deepEqual(messages, ['Feedback submission failed']);
});

test('private inbox receives the report and verified screenshot links with fixed labels', async () => {
  const { relay, issues, uploads, release } = githubFixture();
  const input = report({ screenshots: [jpeg], details: 'Line one\r\n![link](https://example.com)\n@someone', title: 'Private title' });
  await relay.submit(input);
  assert.deepEqual(uploads, [jpeg]);
  const [issue] = issues;
  assert.deepEqual(issue.labels, ['app: Plinket', 'feedback']);
  assert.doesNotMatch(issue.title, /Private title/);
  assert.match(issue.body, /    Private title\n    \n    Line one\n    !\[link\].*\n    @someone/);
  assert.match(issue.body, /App: 1.1.0 \(2\)\n    OS: 27.2\n    Locale: en-US/);
  assert.ok(issue.body.includes('https://github.com/owner/inbox/releases/download/plinket-screenshots/' + release.assets[0].name));
});

test('refuses public, renamed, disabled or archived inboxes before sending any report content', async () => {
  for (const change of [{ private: false }, { visibility: 'public' }, { full_name: 'other/inbox' },
    { archived: true }, { disabled: true }, { has_issues: false }]) {
    const { repo, relay, uploads, issues } = githubFixture();
    await relay.checkInbox();
    Object.assign(repo, change);
    await assert.rejects(relay.submit(report({ screenshots: [jpeg] })), /private/);
    assert.deepEqual([uploads, issues], [[], []]);
  }
});

test('failed second upload leaves no partial issue and a restart reuses the first screenshot', async () => {
  const f = githubFixture();
  f.failUpload = 2;
  const input = report({ screenshots: [jpeg, jpeg] });
  await assert.rejects(f.relay.submit(input), /503/);
  assert.equal(f.issues.length, 0);
  await new GitHubRelay(f.config).submit(input);
  assert.equal(f.uploads.length, 3);
  assert.equal(f.issues.length, 1);
  assert.equal(f.release.assets.length, 2);
});

test('does not link unconfirmed screenshot data or acknowledge a failed issue', async () => {
  const f = githubFixture();
  f.rejectIssue = true;
  const input = report({ screenshots: [jpeg] });
  await assert.rejects(f.relay.submit(input), /403/);
  f.release.assets[0].digest = 'wrong';
  f.rejectIssue = false;
  await assert.rejects(f.relay.submit(input), /Screenshot not confirmed/);
  assert.equal(f.issues.length, 0);
});

test('concurrent retries and closed issues on subsequent pages do not create duplicates', async () => {
  const f = githubFixture();
  const input = report();
  await Promise.all([f.relay.submit(input), f.relay.submit(input)]);
  f.issues[0].state = 'closed';
  f.issues.unshift(...Array(100).fill({ body: 'Other feedback' }));
  await new GitHubRelay(f.config).submit(input);
  assert.equal(f.attempts, 1);
});

test('reconciles an issue after a lost response and ignores pull requests with the same marker', async () => {
  const f = githubFixture();
  const input = report();
  f.loseResponse = true;
  f.issues.push({ pull_request: {}, body: `<!-- plinket-in-app:${input.id} -->` });
  await f.relay.submit(input);
  assert.equal(f.attempts, 1);
  assert.equal(f.issues.length, 2);
});

test('does not create issues if the existing issue list is unavailable', async () => {
  const f = githubFixture();
  const relay = new GitHubRelay({ ...f.config, fetcher: (url, init) =>
    url.includes('/issues?') ? Response.json({}) : f.config.fetcher(url, init) });
  await assert.rejects(relay.submit(report()), /Invalid issue list/);
  assert.equal(f.attempts, 0);
});

test('caps concurrent submissions instead of starting unbounded upstream work', async t => {
  let release;
  const blocked = new Promise(resolve => { release = resolve; });
  let notify;
  const allStarted = new Promise(resolve => { notify = resolve; });
  let active = 0;
  const fixture = await serverFixture(t, {
    relay: { submit: async () => { if (++active === 4) notify(); await blocked; } },
  });
  const pending = Array.from({ length: 4 }, () => fixture.send(report()));
  await allStarted;
  try {
    assert.equal((await fixture.send(report())).status, 503);
    assert.equal(active, 4);
  } finally {
    release();
    for (const response of await Promise.all(pending)) assert.equal(response.status, 201);
  }
});

test('global rate cap also limits submissions spread across client IPs', async t => {
  const fixture = await serverFixture(t, { trustProxy: true });
  for (let i = 0; i < 50; i++) {
    assert.equal((await fixture.send(report(), {
      headers: { 'Content-Type': 'application/json', 'X-Forwarded-For': `client-${i}` },
    })).status, 201);
  }
  assert.equal((await fixture.send(report(), {
    headers: { 'Content-Type': 'application/json', 'X-Forwarded-For': 'another-client' },
  })).status, 429);
  assert.equal(fixture.reports.length, 50);
});
