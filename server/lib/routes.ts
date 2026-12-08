/**
 * The CoinGecko allowlist: the only upstream paths and query parameters the proxy will call.
 * Everything else gets a 400 or 404 from the proxy and never reaches CoinGecko.
 *
 * Paths are relative to the API root (`https://pro-api.coingecko.com/api/v3/` or
 * `https://api.coingecko.com/api/v3/`). The network is always `solana`.
 *
 * Cache times (seconds) are sent as `Cache-Control: public, s-maxage=<sMaxAge>,
 * stale-while-revalidate=<swr>` on successful responses, so Vercel's CDN answers repeat
 * calls without running the function or spending CoinGecko credits:
 * - prices, pools, trades, wallet balances: 30 s (+60 s stale)
 * - token and pool lists, OHLCV, new pools: 60 s (+120 s stale)
 * - search, trending, wallet PnL: 120 s (+240 s stale)
 * - token info and top holders: 300 s (+600 s stale)
 * Gated routes (Analyst endpoints) send `private, max-age=<sMaxAge>` instead, so only the signed-in
 * phone caches them.
 */

/** Solana base58 address (wallet, mint or pool): 32 to 44 base58 characters. */
export const SOLANA_ADDRESS = /^[1-9A-HJ-NP-Za-km-z]{32,44}$/;

/** Most mint addresses one batch price call may carry (the Demo plan's limit is 30). */
export const MAX_PRICE_ADDRESSES = 30;

export type Rule =
  | { type: 'bool' }
  | { type: 'enum'; values: readonly string[] }
  | { type: 'int'; min: number; max: number }
  | { type: 'decimal'; min: number; max: number }
  /** Comma-separated subset of fixed values, e.g. `include=base_token,dex`. */
  | { type: 'enumList'; values: readonly string[] }
  /** Comma-separated list of items matching `item`, at most `max` of them. */
  | { type: 'list'; item: RegExp; max: number }
  /** Free text (search query): length-limited, no control characters. */
  | { type: 'text'; maxLength: number }
  /** A value that must match `pattern` (e.g. an opaque pagination cursor). */
  | { type: 'pattern'; pattern: RegExp }
  /** `base`, `quote` or a Solana token address. */
  | { type: 'tokenSide' };

export type PathParam = 'address' | 'mints' | 'timeframe';

export interface CacheTimes {
  sMaxAge: number;
  swr: number;
}

export interface Route {
  /** Short name, used in tests and docs. */
  id: string;
  /** Path segments; `{name}` marks a path parameter. */
  path: readonly string[];
  /** How each path parameter is validated. */
  pathParams?: Readonly<Record<string, PathParam>>;
  /** Allowed query parameters. Anything not listed is rejected. */
  query: Readonly<Record<string, Rule>>;
  /** Query parameters the client must send. */
  required?: readonly string[];
  /** Query parameters forced to a value when the client leaves them out. */
  defaults?: Readonly<Record<string, string>>;
  /** Extra cross-parameter check; returns an error message or null. */
  check?: (pathValues: Readonly<Record<string, string>>, query: ReadonlyMap<string, string>) => string | null;
  cache: CacheTimes;
  /**
   * Paid-plan (Analyst) endpoints: they need a SIWS session (`Authorization: Bearer <token>`), so
   * strangers who find the URL can't spend the shared quota. Their answers are cached privately
   * (`private, max-age`), never on the CDN. See SAMPLE_WALLETS for the one exception.
   */
  gated?: boolean;
}

/**
 * Public sample wallet the app's "Try a sample wallet" button shows. Its balances are open without a
 * session and keep the normal public CDN cache, so the demo works for anyone without signing in.
 */
export const SAMPLE_WALLETS: ReadonlySet<string> = new Set(['86xCnPeV69n6t3DnyGvkKobf9FdN2H9oiVDdaMpo2MMY']);

const bool: Rule = { type: 'bool' };
/** Pool lists: 20 per page; pages past 10 need Analyst or above, so 10 keeps every plan working. */
const page: Rule = { type: 'int', min: 1, max: 10 };
/** Wallet endpoints document no page maximum; 50 is a sane cap. */
const walletPage: Rule = { type: 'int', min: 1, max: 50 };
const poolInclude: Rule = { type: 'enumList', values: ['base_token', 'quote_token', 'dex'] };
const solanaOnly: Rule = { type: 'enum', values: ['solana'] };
const usdAmount: Rule = { type: 'decimal', min: 0, max: 1_000_000_000 };
/** Trade lists: `cursor` is `meta.next_cursor` from the previous page, passed back unchanged. */
const tradePaging = {
  trading_period: { type: 'enum', values: ['1d', '7d', '30d'] },
  include_anomalous: bool,
  cursor: { type: 'pattern', pattern: /^[A-Za-z0-9_\-=+/.:]{1,256}$/ },
  per_page: { type: 'int', min: 1, max: 300 },
} as const satisfies Record<string, Rule>;

const PRICE: CacheTimes = { sMaxAge: 30, swr: 60 };
const MARKET: CacheTimes = { sMaxAge: 60, swr: 120 };
const DISCOVERY: CacheTimes = { sMaxAge: 120, swr: 240 };
const STATIC: CacheTimes = { sMaxAge: 300, swr: 600 };

/**
 * Allowed `aggregate` values per OHLCV timeframe (CoinGecko onchain OHLCV docs). The `second`
 * timeframe exists too, but it is Analyst-only and the app doesn't need it.
 */
const OHLCV_AGGREGATE: Readonly<Record<string, readonly string[]>> = {
  minute: ['1', '5', '15'],
  hour: ['1', '4', '12'],
  day: ['1'],
};

export const ROUTES: readonly Route[] = [
  {
    id: 'wallet_balances',
    gated: true,
    path: ['onchain', 'wallets', '{address}', 'balances'],
    pathParams: { address: 'address' },
    query: {
      networks: solanaOnly,
      sort: { type: 'enum', values: ['value_usd_desc', 'value_usd_asc'] },
      token_type: { type: 'enum', values: ['native', 'non_native'] },
      value_usd_min: usdAmount,
      reserve_in_usd_min: usdAmount,
      page: walletPage,
      per_page: { type: 'int', min: 1, max: 100 },
    },
    defaults: { networks: 'solana' },
    cache: PRICE,
  },
  {
    id: 'wallet_pnl',
    gated: true,
    path: ['onchain', 'wallets', '{address}', 'pnl'],
    pathParams: { address: 'address' },
    query: {
      networks: solanaOnly,
      sort: {
        type: 'enum',
        values: ['realized_pnl_usd_desc', 'unrealized_pnl_usd_desc', 'total_buy_usd_desc', 'total_sell_usd_desc'],
      },
      page: walletPage,
      per_page: { type: 'int', min: 1, max: 300 },
    },
    defaults: { networks: 'solana' },
    cache: DISCOVERY,
  },
  {
    id: 'token_info',
    path: ['onchain', 'networks', 'solana', 'tokens', '{mint}', 'info'],
    pathParams: { mint: 'address' },
    query: {},
    cache: STATIC,
  },
  {
    id: 'token',
    path: ['onchain', 'networks', 'solana', 'tokens', '{mint}'],
    pathParams: { mint: 'address' },
    query: {
      include: { type: 'enumList', values: ['top_pools'] },
      include_composition: bool,
      include_inactive_source: bool,
    },
    cache: MARKET,
  },
  {
    id: 'token_pools',
    path: ['onchain', 'networks', 'solana', 'tokens', '{mint}', 'pools'],
    pathParams: { mint: 'address' },
    query: {
      include: poolInclude,
      include_gt_community_data: bool,
      include_inactive_source: bool,
      page,
      sort: { type: 'enum', values: ['h24_volume_usd_liquidity_desc', 'h24_tx_count_desc', 'h24_volume_usd_desc'] },
    },
    cache: MARKET,
  },
  {
    id: 'token_top_holders',
    gated: true,
    path: ['onchain', 'networks', 'solana', 'tokens', '{mint}', 'top_holders'],
    pathParams: { mint: 'address' },
    query: {
      // "Any integer or max"; Solana allows at most 40.
      holders: { type: 'enum', values: ['max', ...Array.from({ length: 40 }, (_, i) => String(i + 1))] },
      include_pnl_details: bool,
    },
    cache: STATIC,
  },
  {
    id: 'token_trades',
    gated: true,
    path: ['onchain', 'networks', 'solana', 'tokens', '{mint}', 'trades'],
    pathParams: { mint: 'address' },
    query: { trade_volume_in_usd_greater_than: usdAmount, ...tradePaging },
    cache: PRICE,
  },
  {
    id: 'pool',
    path: ['onchain', 'networks', 'solana', 'pools', '{pool}'],
    pathParams: { pool: 'address' },
    query: {
      include: poolInclude,
      include_volume_breakdown: bool,
      include_composition: bool,
    },
    cache: PRICE,
  },
  {
    id: 'pool_ohlcv',
    path: ['onchain', 'networks', 'solana', 'pools', '{pool}', 'ohlcv', '{timeframe}'],
    pathParams: { pool: 'address', timeframe: 'timeframe' },
    query: {
      aggregate: { type: 'enum', values: ['1', '4', '5', '12', '15'] },
      before_timestamp: { type: 'int', min: 1, max: 9_999_999_999 },
      limit: { type: 'int', min: 1, max: 1000 },
      currency: { type: 'enum', values: ['usd', 'token'] },
      token: { type: 'tokenSide' },
      include_empty_intervals: bool,
    },
    check: (path, query) => {
      const aggregate = query.get('aggregate');
      const allowed = OHLCV_AGGREGATE[path.timeframe ?? ''] ?? [];
      return aggregate === undefined || allowed.includes(aggregate)
        ? null
        : `aggregate must be one of ${allowed.join(', ')} for the ${path.timeframe} timeframe`;
    },
    cache: MARKET,
  },
  {
    id: 'pool_trades',
    path: ['onchain', 'networks', 'solana', 'pools', '{pool}', 'trades'],
    pathParams: { pool: 'address' },
    query: {
      trade_volume_in_usd_greater_than: usdAmount,
      token: { type: 'tokenSide' },
      // trading_period, cursor and per_page need Analyst or above; without them CoinGecko
      // returns the last 300 trades of the past 24 hours.
      ...tradePaging,
    },
    cache: PRICE,
  },
  {
    id: 'token_price',
    path: ['onchain', 'simple', 'networks', 'solana', 'token_price', '{mints}'],
    pathParams: { mints: 'mints' },
    query: {
      include_market_cap: bool,
      mcap_fdv_fallback: bool,
      include_24hr_vol: bool,
      include_24hr_price_change: bool,
      include_total_reserve_in_usd: bool,
      include_inactive_source: bool,
    },
    cache: PRICE,
  },
  {
    id: 'trending_pools',
    path: ['onchain', 'networks', 'solana', 'trending_pools'],
    query: {
      include: poolInclude,
      include_gt_community_data: bool,
      page,
      duration: { type: 'enum', values: ['5m', '1h', '6h', '24h'] },
    },
    cache: DISCOVERY,
  },
  {
    id: 'new_pools',
    path: ['onchain', 'networks', 'solana', 'new_pools'],
    query: {
      include: poolInclude,
      include_gt_community_data: bool,
      page,
    },
    cache: MARKET,
  },
  {
    id: 'search_pools',
    path: ['onchain', 'search', 'pools'],
    query: {
      query: { type: 'text', maxLength: 100 },
      network: solanaOnly,
      include: poolInclude,
      page,
    },
    required: ['query'],
    defaults: { network: 'solana' },
    cache: DISCOVERY,
  },
  {
    id: 'simple_price',
    path: ['simple', 'price'],
    query: {
      ids: { type: 'list', item: /^[a-z0-9][a-z0-9._-]{0,99}$/, max: 25 },
      vs_currencies: { type: 'list', item: /^[a-z]{2,8}$/, max: 10 },
      include_market_cap: bool,
      include_24hr_vol: bool,
      include_24hr_change: bool,
      include_last_updated_at: bool,
      precision: {
        type: 'enum',
        values: ['full', ...Array.from({ length: 19 }, (_, i) => String(i))],
      },
    },
    required: ['ids', 'vs_currencies'],
    cache: PRICE,
  },
];
