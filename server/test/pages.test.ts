import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, test } from 'node:test';

// The public pages: the landing page, the privacy policy and the terms (the app links to /privacy and /terms; the
// Solana dApp Store needs each on its own public HTTPS page).
const root = join(__dirname, '..');
const page = (name: string) => readFileSync(join(root, 'public', name), 'utf8');

type Rewrite = { source: string; destination: string };

describe('public pages', () => {
  test('vercel.json serves /privacy and /terms, and keeps the assetlinks and API rewrites', () => {
    const config = JSON.parse(readFileSync(join(root, 'vercel.json'), 'utf8')) as { rewrites: Rewrite[] };
    const find = (source: string) => config.rewrites.find((r) => r.source === source)?.destination;
    assert.equal(find('/privacy'), '/privacy.html');
    assert.equal(find('/terms'), '/terms.html');
    assert.equal(find('/.well-known/assetlinks.json'), '/api/assetlinks');
    assert.equal(find('/api/(.+)'), '/api?__route=$1');
    for (const r of config.rewrites) {
      if (r.destination.endsWith('.html')) assert.ok(existsSync(join(root, 'public', r.destination)), r.destination);
    }
  });

  for (const name of ['index.html', 'privacy.html', 'terms.html']) {
    test(`${name}: a titled page with the CoinGecko attribution and links to the other pages`, () => {
      const html = page(name);
      assert.match(html, /<title>[^<]+<\/title>/);
      assert.match(html, /<meta name="viewport"/);
      assert.match(html, /Data provided by CoinGecko/);
      if (name !== 'privacy.html') assert.match(html, /href="\/privacy"/);
      if (name !== 'terms.html') assert.match(html, /href="\/terms"/);
      // No e-mail addresses on public pages: contact goes through GitHub issues.
      assert.doesNotMatch(html, /[\w.+-]+@[\w-]+\.[a-z]{2,}/i);
    });
  }

  test('the privacy policy describes the in-app deletion and the data that leaves the phone', () => {
    const html = page('privacy.html');
    assert.match(html, /Delete my data/);
    assert.match(html, /CoinGecko/);
    assert.match(html, /Vercel/);
    assert.match(html, /Seeker Genesis Token/);
    assert.match(html, /seed phrase/);
  });

  test('the terms say it is not financial advice and not a wallet', () => {
    const html = page('terms.html');
    assert.match(html, /Not financial advice/);
    assert.match(html, /Not a wallet/);
  });
});
