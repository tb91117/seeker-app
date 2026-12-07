/**
 * Vercel Function (Node.js runtime, web-standard `fetch` handler). One function serves every
 * /api route: vercel.json rewrites /api/<anything> here, and lib/proxy.ts routes by path.
 *
 * The package is CommonJS and relative imports have no extension on purpose. Vercel compiles
 * each .ts file and traces imports with @vercel/nft, which finds `../lib/proxy` as
 * `lib/proxy.ts` but does not map an ESM-style `../lib/proxy.js` to the .ts source.
 */
import { handle } from '../lib/proxy';

export default {
  fetch(request: Request): Promise<Response> {
    return handle(request, process.env);
  },
};
