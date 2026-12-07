/**
 * Vercel Function for /.well-known/assetlinks.json (rewritten here by vercel.json). See lib/assetlinks.ts.
 * Relative import without extension on purpose (see api/index.ts).
 */
import { assetLinksResponse } from '../lib/assetlinks';

export default {
  fetch(request: Request): Response {
    return assetLinksResponse(request);
  },
};
