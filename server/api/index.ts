/**
 * Vercel Function (Node.js runtime, web-standard `fetch` handler). One function serves every
 * /api route: vercel.json rewrites /api/<anything> here, and lib/proxy.ts routes by path.
 */
import { handle } from '../lib/proxy.js';

export default {
  fetch(request: Request): Promise<Response> {
    return handle(request, process.env);
  },
};
