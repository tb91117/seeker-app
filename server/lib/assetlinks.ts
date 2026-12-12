/**
 * Digital Asset Links for the Tailguard Android app, served at /.well-known/assetlinks.json
 * (vercel.json rewrites that path to the `api/assetlinks` function).
 *
 * Wallets verify the app's MWA identity (https://tailguard-api.vercel.app) with this file. The Solana
 * Mobile verifier (solana-mobile/digital-asset-links-android) needs a 200 with
 * `Content-Type: application/json` exactly, without a charset, and follows no redirects. Vercel's static
 * hosting adds `; charset=utf-8` to .json files, so a function serves it instead.
 *
 * Each entry in SHA256_CERT_FINGERPRINTS is the SHA-256 of a signing certificate (uppercase hex with
 * colons): the release certificate that signs the published APKs, and the debug certificate of the build PC
 * (development builds).
 */
export const PACKAGE_NAME = 'app.tailguard';

export const SHA256_CERT_FINGERPRINTS: readonly string[] = [
  // Release certificate (CN=Tailguard, O=Tailguard), from `apksigner verify --print-certs` on a release APK.
  '8F:EA:7B:65:A7:A9:75:87:BD:46:DA:48:10:FE:C1:FF:1D:BC:B7:A1:54:6B:67:3D:DF:43:76:84:46:29:46:A7',
  // Debug certificate (CN=Android Debug) of the build PC, from `apksigner verify --print-certs`.
  '25:54:BD:EA:0F:57:3A:84:D8:5B:AE:7B:C1:BB:A8:D0:86:45:12:72:8D:65:AF:5F:6F:FC:54:8F:01:F4:80:A8',
];

export const ASSET_LINKS = [
  {
    relation: ['delegate_permission/common.handle_all_urls'],
    target: {
      namespace: 'android_app',
      package_name: PACKAGE_NAME,
      sha256_cert_fingerprints: SHA256_CERT_FINGERPRINTS,
    },
  },
];

export function assetLinksResponse(request: Request): Response {
  if (request.method !== 'GET' && request.method !== 'HEAD') {
    return new Response(null, { status: 405, headers: { allow: 'GET, HEAD' } });
  }
  const body = JSON.stringify(ASSET_LINKS, null, 2);
  return new Response(request.method === 'HEAD' ? null : body, {
    status: 200,
    headers: {
      'content-type': 'application/json',
      'cache-control': 'public, max-age=300, s-maxage=300',
    },
  });
}
