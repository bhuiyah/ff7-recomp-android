# Community setups server (FF7Recomp, FF8Recomp, FF9Recomp)

A Cloudflare Worker with a D1 database. Players share a profile's mod list from the app, and others use it and vote on it. Shared setups may name **catalog mods only**, checked against the 7th Heaven catalogs, and never a download link. Each one waits for review on `/admin` before anyone can see it.

Free tier: 100,000 requests a day and 5 GB of D1 storage, which is far more than this needs.

## Deploying: one command
On a Mac or Linux machine with Node.js (`brew install node`):
```
git clone -b community-server https://github.com/bhuiyah/ff7-recomp-android.git ff7-community-server
cd ff7-community-server
bash deploy.sh
```
It signs in to Cloudflare in your browser, where you click Allow. On a new account it also asks for a workers.dev subdomain. Then it creates the database and tables, deploys, and sets the two secrets. It prints your admin password once, so save it, and it prints the server address. Running it again is safe.

Put the address in FF7Recomp's `setups/setups.json` as `"community"` (FF8 and FF9 read their own). Review shared setups at `<address>/admin`.

## Deploying by hand
1. Create a free Cloudflare account at dash.cloudflare.com. Only you can do this step.
2. In this folder:
   ```
   npx wrangler@4.162.0 login
   npx wrangler@4.162.0 d1 create ff7recomp-community
   ```
   Copy the `database_id` it prints into `wrangler.toml`.
3. Set up the database and the two secrets. Use long random values for both secrets, and keep the admin token to yourself.
   ```
   npx wrangler@4.162.0 d1 execute ff7recomp-community --remote --file schema.sql
   npx wrangler@4.162.0 secret put SALT
   npx wrangler@4.162.0 secret put ADMIN_TOKEN
   ```
4. Deploy:
   ```
   npx wrangler@4.162.0 deploy
   ```
   This prints the address, for example `https://ff7recomp-community.<you>.workers.dev`. Put it in `setups/setups.json` as `"community"` and push: the app reads it from there, so no new release is needed. Only an `https://` address is accepted.
5. To review shared setups, open `<address>/admin`, enter the admin token, then choose Publish or Reject.

## Security and privacy
### No IP addresses
- No IP address is stored or logged anywhere. Workers Logs and Logpush are off in `wrangler.toml`, and the code never logs request data.
- The daily limits key on an address hashed under a random key made for that day only. The key is deleted the day after, so past rows can't be traced back to an address even by someone holding the database and every secret.
- Until that deletion, someone holding the database itself (Cloudflare, or whoever controls the account) could work out the addresses behind that day's rows.
- The per-minute limit (60 requests per address) uses Cloudflare's rate-limiting binding, whose counters stay at Cloudflare's edge and never reach the database.

### Install IDs
- Each phone is known only by a random ID the app makes for itself. It travels in the `X-Install` header, never in a URL, and is stored only as an HMAC under the `SALT` secret.
- No reply, public or admin, ever includes who shared a setup.

### Requests
- All queries bind their values, and errors return a short message, never a stack trace.
- Request bodies are JSON only, capped at 32 KB however they're sent. No CORS is granted, so other websites can't send requests on a visitor's behalf.
- Names and descriptions:
  - lose control, invisible and direction-override characters, so a name can't disguise itself;
  - can't contain links;
  - are published only after review.
- Shared setups may name only 7th Heaven catalog mods, never a link.

### Admin and limits
- The admin token must be at least 32 characters, or admin is switched off. It is compared in constant time.
- The review page:
  - runs under a strict Content Security Policy (CSP): its script is allowed only by hash, with no inline handlers;
  - can't be framed and sends no referrer;
  - keeps the token for the browser tab only.
- Daily limits per install and per address:
  - 5 shares;
  - 40 uses and 40 votes;
  - no more than 5 setups waiting for review at once.

## Tested
`wrangler dev --local` with a 42-check end-to-end script on 2026-11-30, all passing. It covered:
- three games on one server: FF9 by Memoria folder; another game's mods refused; separate lists per game;
- the security headers, and that no CORS is granted;
- refusals: the install ID in a URL or body, non-JSON and oversized bodies, a non-catalog mod, a link in a name, a wrong admin token;
- direction-override characters stripped from names;
- review: pending setups stay hidden until approved;
- counting: one use and one vote per install;
- ownership: withdrawing works for your own setups only;
- the share and per-minute rate limits;
- the admin page's CSP;
- a full database dump containing no address and no raw install ID;
- the daily job deleting old day keys and rate rows.
