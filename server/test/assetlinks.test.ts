import assert from 'node:assert/strict';
import { describe, test } from 'node:test';
import { ASSET_LINKS, PACKAGE_NAME, SHA256_CERT_FINGERPRINTS, assetLinksResponse } from '../lib/assetlinks';

const URL = 'https://tailguard-api.vercel.app/.well-known/assetlinks.json';

describe('assetlinks.json', () => {
  test('GET answers 200 with Content-Type exactly application/json (the Solana Mobile verifier needs it)', async () => {
    const res = assetLinksResponse(new Request(URL));
    assert.equal(res.status, 200);
    assert.equal(res.headers.get('content-type'), 'application/json');
    const body = await res.json();
    assert.deepEqual(body, JSON.parse(JSON.stringify(ASSET_LINKS)));
  });

  test('one handle_all_urls statement for the app package with valid fingerprints', () => {
    assert.equal(ASSET_LINKS.length, 1);
    const [statement] = ASSET_LINKS;
    assert.deepEqual(statement?.relation, ['delegate_permission/common.handle_all_urls']);
    assert.equal(statement?.target.namespace, 'android_app');
    assert.equal(statement?.target.package_name, PACKAGE_NAME);
    assert.equal(PACKAGE_NAME, 'app.tailguard');
    assert.ok(SHA256_CERT_FINGERPRINTS.length >= 1);
    for (const fp of SHA256_CERT_FINGERPRINTS) {
      assert.match(fp, /^(?:[0-9A-F]{2}:){31}[0-9A-F]{2}$/);
    }
  });

  test('HEAD has no body; other methods are 405', async () => {
    const head = assetLinksResponse(new Request(URL, { method: 'HEAD' }));
    assert.equal(head.status, 200);
    assert.equal(await head.text(), '');
    const post = assetLinksResponse(new Request(URL, { method: 'POST', body: '{}' }));
    assert.equal(post.status, 405);
    assert.equal(post.headers.get('allow'), 'GET, HEAD');
  });
});
