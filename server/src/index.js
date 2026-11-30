// FF7Recomp / FF8Recomp / FF9Recomp community setups: a Cloudflare Worker over a D1 database.
// One deployment serves all three ports; every request names its game (game=ff7|ff8|ff9,
// ff7 when left out).
//
// Players share a profile's mod list from the app. A shared setup names catalog mods only
// (7th Heaven catalog GUIDs, checked here against the catalogs), never a download link, so
// using one can only download what the catalogs already offer. Names and descriptions are
// free text, so every shared setup waits for review (the /admin page) before anyone sees it.
//
// Privacy and security:
// - No IP address is ever stored or logged. A daily rate limit keys on an HMAC of the address
//   under a random key made for that day alone, kept only until the day after and then
//   deleted: past rows can't be linked back to an address even with the database and every
//   secret (and IPv4's small space can't be brute-forced without that key). A per-minute
//   limit uses Cloudflare's rate-limiting binding (counters kept at the edge, never here).
// - The app's install ID is random (made on the phone), sent in a header (never in a URL),
//   and stored only as an HMAC under the SALT secret.
// - Responses never include who shared a setup, an install hash, or any request detail.
// - Every query binds its values; errors return a short message, never a stack.
// - Admin: a long ADMIN_TOKEN (32+ characters, or admin is off) compared in constant time;
//   the review page has a strict Content-Security-Policy and can't be framed.
// - Workers logs are off (wrangler.toml); console output carries no request data.
//
// API (JSON):
//   GET  /v1/setups?game=ff7&sort=popular|new   approved setups of a game, with uses and votes
//   POST /v1/setups                          share {game, name, description, mods: [{id, options}], app}
//   POST /v1/setups/:id/use                  counted once per install
//   POST /v1/setups/:id/vote                 {on}  one vote per install
//   GET  /v1/mine?game=ff7                   the setups this install shared, with their status
//   DELETE /v1/setups/:id                    the sharer withdraws theirs
//   (the install ID goes in the X-Install header)
//   GET  /admin                              review page (ADMIN_TOKEN)
//   GET  /v1/admin/pending, POST /v1/admin/setups/:id/approve|reject   (Bearer ADMIN_TOKEN)

// Each game's mod catalogs, as its app subscribes to them, and the id a mod is known by.
const GAMES = {
  ff7: { kind: 'guid', urls: [   // 7th Heaven
    'https://github.com/tsunamods-codes/7th-Heaven-Catalogs/releases/download/canary/qhimm.xml',
    'https://github.com/tsunamods-codes/7th-Heaven-Catalogs/releases/download/canary/sega.xml'] },
  ff8: { kind: 'guid', urls: [   // Junction VIII
    'https://github.com/tsunamods-codes/Junction-VIII-Catalogs/releases/download/canary/tsunamods.xml'] },
  ff9: { kind: 'folder', urls: [ // Memoria: a mod is its InstallationPath
    'https://raw.githubusercontent.com/Albeoris/Memoria/mod-catalog/MemoriaCatalog.xml'] },
};
const FOLDER = /^[A-Za-z0-9 _.()\[\]+-]{1,80}$/;
function gameOf(v) {
  const g = String(v || 'ff7').toLowerCase();
  if (!GAMES[g]) fail(400, 'unknown game');
  return g;
}
function modId(game, raw) {
  const s = String(raw || '').trim();
  return GAMES[game].kind === 'guid' ? s.toLowerCase() : s.toLowerCase();
}
function validId(game, id) {
  return GAMES[game].kind === 'guid' ? GUID.test(id) : FOLDER.test(id);
}
const LIMITS = { share: 5, use: 40, vote: 40 };      // per install and per address, per day
const MAX_MODS = 60, MAX_NAME = 40, MAX_DESC = 300;
const GUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;

export default {
  async fetch(req, env, ctx) {
    try {
      // per minute, per address, at Cloudflare's edge (nothing is stored here)
      if (env.MINUTE && !(await env.MINUTE.limit({ key: req.headers.get('cf-connecting-ip') || 'local' })).success)
        return json({ error: 'slow down a little' }, 429);
      return await route(req, env, ctx);
    } catch (e) {
      if (e instanceof Reply) return e.response;
      console.error('error: ' + (e && e.message || 'unknown'));   // no request data in logs
      return json({ error: 'server error' }, 500);
    }
  },
  async scheduled(event, env, ctx) {
    ctx.waitUntil(Promise.all([...Object.keys(GAMES).map(g => refreshCatalog(env, g).catch(() => {})), forgetOldDays(env)]));
  },
};

/** Old rate-limit rows and day keys go: nothing links a past day's rows to an address. */
async function forgetOldDays(env) {
  const d = today();
  await env.DB.batch([
    env.DB.prepare('DELETE FROM limits WHERE day < ?').bind(d - 1),
    env.DB.prepare("DELETE FROM meta WHERE key LIKE 'daykey:%' AND key < ?").bind('daykey:' + String(d - 1).padStart(8, '0')),
  ]);
}

const SECURITY_HEADERS = {
  'x-content-type-options': 'nosniff',
  'referrer-policy': 'no-referrer',
  'x-frame-options': 'DENY',
  'strict-transport-security': 'max-age=31536000',
};

class Reply { constructor(r) { this.response = r; } }
const fail = (status, error) => { throw new Reply(json({ error }, status)); };

function json(body, status = 200, extra = {}) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'content-type': 'application/json; charset=utf-8', 'cache-control': 'no-store', ...SECURITY_HEADERS, ...extra },
  });
}

async function route(req, env, ctx) {
  const url = new URL(req.url);
  const p = url.pathname.replace(/\/+$/, '') || '/';
  const m = req.method;
  if (m === 'GET' && p === '/v1/setups') return list(env, url);
  if (m === 'POST' && p === '/v1/setups') return share(req, env, ctx);
  if (m === 'GET' && p === '/v1/mine') return mine(req, env, url);
  let r;
  if ((r = p.match(/^\/v1\/setups\/([a-z0-9]{8,16})\/(use|vote)$/)) && m === 'POST') return r[2] === 'use' ? use(req, env, r[1]) : vote(req, env, r[1]);
  if ((r = p.match(/^\/v1\/setups\/([a-z0-9]{8,16})$/)) && m === 'DELETE') return withdraw(req, env, r[1]);
  if (p === '/admin' && m === 'GET') return adminPage();
  if (p.startsWith('/v1/admin/')) return admin(req, env, p, m);
  if (p === '/' && m === 'GET') return json({ service: 'FF7Recomp community setups', api: '/v1/setups' });
  return json({ error: 'not found' }, 404);
}

// ------------------------------------------------------------------ helpers
async function hmacWith(secret, text) {
  const key = await crypto.subtle.importKey('raw', new TextEncoder().encode(secret), { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  const sig = await crypto.subtle.sign('HMAC', key, new TextEncoder().encode(text));
  return [...new Uint8Array(sig)].slice(0, 16).map(b => b.toString(16).padStart(2, '0')).join('');
}
function salt(env) {
  if (!env.SALT || env.SALT.length < 32) fail(503, 'server not configured');
  return env.SALT;
}
const hmac = (env, text) => hmacWith(salt(env), text);

/** Today's random key for address hashes (made on first use, deleted the day after). */
async function dayKey(env, day) {
  const k = 'daykey:' + String(day).padStart(8, '0');
  const fresh = [...crypto.getRandomValues(new Uint8Array(32))].map(b => b.toString(16).padStart(2, '0')).join('');
  await env.DB.prepare('INSERT OR IGNORE INTO meta (key, value) VALUES (?, ?)').bind(k, fresh).run();
  return (await env.DB.prepare('SELECT value FROM meta WHERE key = ?').bind(k).first()).value;
}
const today = () => Math.floor(Date.now() / 86400000);
const now = () => Math.floor(Date.now() / 1000);

/** The JSON body, at most 32 KB however it is sent; JSON only (so other sites can't post here
 *  without a CORS preflight, which this server never grants). */
async function body(req) {
  if (!(req.headers.get('content-type') || '').toLowerCase().startsWith('application/json')) fail(415, 'JSON only');
  if (Number(req.headers.get('content-length') || 0) > 32768) fail(413, 'too large');
  const buf = await req.arrayBuffer();
  if (buf.byteLength > 32768) fail(413, 'too large');
  try { return JSON.parse(new TextDecoder().decode(buf)); } catch { fail(400, 'not JSON'); }
}

/** The install's hash; the app's random ID (16-64 characters of [A-Za-z0-9-]) in X-Install. */
async function installOf(env, req) {
  const id = req.headers.get('x-install') || '';
  if (!/^[A-Za-z0-9-]{16,64}$/.test(id)) fail(400, 'install id missing');
  return hmac(env, 'install:' + id);
}

/** Counts one action for the install and the address; refuses past the day's limit. */
async function limit(env, req, what, install) {
  const day = today();
  const addr = req.headers.get('cf-connecting-ip') || 'local';
  const dk = await dayKey(env, day);
  for (const k of [await hmac(env, `${what}:i:${install}:${day}`), await hmacWith(dk, `${what}:a:${addr}`)]) {
    const row = await env.DB.prepare('INSERT INTO limits (key, day, n) VALUES (?, ?, 1) ON CONFLICT(key) DO UPDATE SET n = n + 1 RETURNING n').bind(k, day).first();
    if (row.n > LIMITS[what]) fail(429, 'too many today, try again tomorrow');
  }
}

/** Plain text: no control, direction-override or invisible characters (they could disguise a
 *  name), spaces collapsed, cut to max. */
function clean(s, max) {
  return String(s || '').normalize('NFC')
    .replace(/[\u0000-\u001f\u007f-\u009f\u200b-\u200f\u202a-\u202e\u2060-\u206f\ufeff\ufff9-\ufffb]/g, ' ')
    .replace(/\s+/g, ' ').trim().slice(0, max);
}

const unxml = s => s.replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&amp;/g, '&');

async function refreshCatalog(env, game) {
  const g = GAMES[game], ids = new Map();
  for (const u of g.urls) {
    const r = await fetch(u, { headers: { 'user-agent': 'FF7Recomp-community/1' } });
    if (!r.ok) throw new Error(`catalog ${u}: HTTP ${r.status}`);
    const xml = await r.text();
    for (const mod of xml.split(/<Mod>/).slice(1)) {
      const raw = (mod.match(g.kind === 'guid' ? /<ID>\s*([^<]+?)\s*<\/ID>/ : /<InstallationPath>\s*([^<]+?)\s*<\/InstallationPath>/) || [])[1];
      const name = unxml((mod.match(/<Name>\s*([^<]*?)\s*<\/Name>/) || [])[1] || '');
      if (!raw) continue;
      const id = modId(game, unxml(raw));
      if (validId(game, id)) ids.set(id, name);
    }
  }
  if (ids.size < 5) throw new Error(`${game} catalogs look empty: ${ids.size}`);
  const st = [env.DB.prepare('DELETE FROM catalog WHERE game = ?').bind(game)];
  for (const [id, name] of ids) st.push(env.DB.prepare('INSERT INTO catalog (game, id, name) VALUES (?, ?, ?)').bind(game, id, name));
  st.push(env.DB.prepare('INSERT INTO meta (key, value) VALUES (?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value').bind('catalog_at:' + game, String(now())));
  await env.DB.batch(st);
  return ids.size;
}

async function catalogIds(env, game) {
  const at = await env.DB.prepare('SELECT value FROM meta WHERE key = ?').bind('catalog_at:' + game).first();
  if (!at || now() - Number(at.value) > 86400) {
    try { await refreshCatalog(env, game); } catch (e) { if (!at) fail(503, 'mod catalogs unavailable, try again later'); }
  }
  const rows = await env.DB.prepare('SELECT id, name FROM catalog WHERE game = ?').bind(game).all();
  return new Map(rows.results.map(r => [r.id, r.name]));
}

function view(r) {
  return { id: r.id, game: r.game, name: r.name, description: r.description, mods: JSON.parse(r.mods), uses: r.uses, votes: r.votes, created: r.created_at, app: r.app_version };
}

// ------------------------------------------------------------------ endpoints
async function list(env, url) {
  const game = gameOf(url.searchParams.get('game'));
  const sort = url.searchParams.get('sort') === 'new' ? 'created_at DESC' : 'votes * 3 + uses DESC, created_at DESC';
  const rows = await env.DB.prepare(`SELECT * FROM setups WHERE game = ? AND status = 'approved' ORDER BY ${sort} LIMIT 100`).bind(game).all();
  return json({ format: 1, setups: rows.results.map(view) }, 200, { 'cache-control': 'public, max-age=60' });
}

async function share(req, env) {
  const b = await body(req);
  const install = await installOf(env, req);
  const game = gameOf(b.game);
  const name = clean(b.name, MAX_NAME), description = clean(b.description, MAX_DESC);
  if (name.length < 3) fail(400, 'give it a name (3 characters or more)');
  if (/(https?:|www\.|\.(com|net|org|io|gg|xyz|ru)\b)/i.test(name + ' ' + description)) fail(400, 'no links in the name or description');
  if (!Array.isArray(b.mods) || b.mods.length === 0) fail(400, 'no mods');
  if (b.mods.length > MAX_MODS) fail(400, 'too many mods');
  const known = await catalogIds(env, game);
  const mods = [], seen = new Set();
  for (const x of b.mods) {
    const id = modId(game, x && x.id);
    if (!validId(game, id) || !known.has(id)) fail(400, 'a mod is not in the mod catalogs: ' + clean(id, 40));
    if (seen.has(id)) continue;
    seen.add(id);
    const options = {};
    if (x.options && typeof x.options === 'object') {
      for (const [k, v] of Object.entries(x.options).slice(0, 50)) {
        if (/^[A-Za-z0-9_.-]{1,64}$/.test(k) && Number.isInteger(v) && Math.abs(v) < 1e6) options[k.toLowerCase()] = v;
      }
    }
    mods.push({ id, name: known.get(id), options });
  }
  await limit(env, req, 'share', install);
  const pending = await env.DB.prepare("SELECT COUNT(*) AS n FROM setups WHERE author = ? AND status = 'pending'").bind(install).first();   // all games
  if (pending.n >= 5) fail(429, 'you have 5 setups waiting for review already');
  const id = [...crypto.getRandomValues(new Uint8Array(6))].map(b => b.toString(16).padStart(2, '0')).join('');
  await env.DB.prepare('INSERT INTO setups (id, game, name, description, mods, author, app_version, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)')
    .bind(id, game, name, description, JSON.stringify(mods), install, clean(b.app, 20), now()).run();
  return json({ id, status: 'pending' }, 201);
}

async function approved(env, id) {
  const r = await env.DB.prepare("SELECT id FROM setups WHERE id = ? AND status = 'approved'").bind(id).first();
  if (!r) fail(404, 'no such setup');
}

async function use(req, env, id) {
  const install = await installOf(env, req);
  await approved(env, id);
  await limit(env, req, 'use', install);
  const ins = await env.DB.prepare('INSERT OR IGNORE INTO uses (setup, install) VALUES (?, ?)').bind(id, install).run();
  if (ins.meta.changes) await env.DB.prepare('UPDATE setups SET uses = uses + 1 WHERE id = ?').bind(id).run();
  const r = await env.DB.prepare('SELECT uses, votes FROM setups WHERE id = ?').bind(id).first();
  return json(r);
}

async function vote(req, env, id) {
  const b = await body(req);
  const install = await installOf(env, req);
  await approved(env, id);
  await limit(env, req, 'vote', install);
  if (b.on === false) {
    const del = await env.DB.prepare('DELETE FROM votes WHERE setup = ? AND install = ?').bind(id, install).run();
    if (del.meta.changes) await env.DB.prepare('UPDATE setups SET votes = votes - 1 WHERE id = ?').bind(id).run();
  } else {
    const ins = await env.DB.prepare('INSERT OR IGNORE INTO votes (setup, install) VALUES (?, ?)').bind(id, install).run();
    if (ins.meta.changes) await env.DB.prepare('UPDATE setups SET votes = votes + 1 WHERE id = ?').bind(id).run();
  }
  const r = await env.DB.prepare('SELECT uses, votes FROM setups WHERE id = ?').bind(id).first();
  const mineRow = await env.DB.prepare('SELECT 1 AS x FROM votes WHERE setup = ? AND install = ?').bind(id, install).first();
  return json({ ...r, voted: !!mineRow });
}

async function mine(req, env, url) {
  const install = await installOf(env, req);
  const game = gameOf(url.searchParams.get('game'));
  const rows = await env.DB.prepare('SELECT * FROM setups WHERE author = ? AND game = ? ORDER BY created_at DESC').bind(install, game).all();
  const voted = await env.DB.prepare('SELECT setup FROM votes WHERE install = ?').bind(install).all();
  return json({ shared: rows.results.map(r => ({ ...view(r), status: r.status })), voted: voted.results.map(r => r.setup) });
}

async function withdraw(req, env, id) {
  const install = await installOf(env, req);
  const del = await env.DB.prepare('DELETE FROM setups WHERE id = ? AND author = ?').bind(id, install).run();
  if (!del.meta.changes) fail(404, 'no such setup of yours');
  await env.DB.batch([env.DB.prepare('DELETE FROM uses WHERE setup = ?').bind(id), env.DB.prepare('DELETE FROM votes WHERE setup = ?').bind(id)]);
  return json({ deleted: id });
}

async function sameSecret(a, b) {
  const enc = new TextEncoder();
  const [x, y] = await Promise.all([crypto.subtle.digest('SHA-256', enc.encode(a)), crypto.subtle.digest('SHA-256', enc.encode(b))]);
  return crypto.subtle.timingSafeEqual(x, y);
}

async function admin(req, env, p, m) {
  const auth = req.headers.get('authorization') || '';
  if (!env.ADMIN_TOKEN || env.ADMIN_TOKEN.length < 32) fail(503, 'admin is off: set a 32+ character ADMIN_TOKEN');
  if (!auth.startsWith('Bearer ') || !(await sameSecret(auth.slice(7), env.ADMIN_TOKEN))) fail(401, 'admin token needed');
  if (m === 'GET' && p === '/v1/admin/pending') {
    const rows = await env.DB.prepare("SELECT * FROM setups WHERE status = 'pending' ORDER BY created_at").all();
    return json({ pending: rows.results.map(view) });
  }
  if (m === 'GET' && p === '/v1/admin/approved') {
    const rows = await env.DB.prepare("SELECT * FROM setups WHERE status = 'approved' ORDER BY created_at DESC LIMIT 200").all();
    return json({ approved: rows.results.map(view) });
  }
  const r = p.match(/^\/v1\/admin\/setups\/([a-z0-9]{8,16})\/(approve|reject|remove)$/);
  if (m === 'POST' && r) {
    const status = r[2] === 'approve' ? 'approved' : 'rejected';
    const up = await env.DB.prepare('UPDATE setups SET status = ?, reviewed_at = ? WHERE id = ?').bind(status, now(), r[1]).run();
    if (!up.meta.changes) fail(404, 'no such setup');
    return json({ id: r[1], status });
  }
  if (m === 'POST' && p === '/v1/admin/refresh-catalog') {
    const out = {};
    for (const g of Object.keys(GAMES)) out[g] = await refreshCatalog(env, g);
    return json(out);
  }
  return json({ error: 'not found' }, 404);
}

let adminCsp;
async function adminPage() {
  if (!adminCsp) {
    const script = ADMIN_PAGE.split('<script>')[1].split('</script>')[0];
    const h = btoa(String.fromCharCode(...new Uint8Array(await crypto.subtle.digest('SHA-256', new TextEncoder().encode(script)))));
    adminCsp = `default-src 'none'; script-src 'sha256-${h}'; style-src 'unsafe-inline'; connect-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'`;
  }
  return new Response(ADMIN_PAGE, { headers: { 'content-type': 'text/html; charset=utf-8', 'cache-control': 'no-store', 'content-security-policy': adminCsp, ...SECURITY_HEADERS } });
}

const ADMIN_PAGE = `<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="referrer" content="no-referrer"><title>FF7Recomp setups review</title>
<style>
:root{--bg:#0e1c64;--card:#1c2f86;--text:#f4f6ff;--dim:#b4c0e4;--accent:#7fd8ff}
body{margin:0;padding:16px;background:var(--bg);color:var(--text);font:15px system-ui,sans-serif}
h1{font-size:20px} .card{background:var(--card);border-radius:10px;padding:12px 14px;margin:10px 0}
.dim{color:var(--dim);font-size:13px} button{font:inherit;padding:6px 14px;margin:6px 6px 0 0;border-radius:6px;border:1px solid #fff4;background:#0006;color:var(--text)}
input{font:inherit;width:min(420px,100%);padding:6px;border-radius:6px;border:1px solid #fff4;background:#0006;color:var(--text)}
ol{margin:6px 0 0 18px;padding:0} .tab{opacity:.6} .tab.on{opacity:1;border-color:var(--accent)}
</style></head><body>
<h1>FF7Recomp community setups</h1>
<p><input id="tok" type="password" placeholder="Admin token" autocomplete="off"> <button id="save">Save</button></p>
<p><button class="tab on" data-tab="pending">Waiting for review</button><button class="tab" data-tab="approved">Published</button></p>
<div id="list" class="dim">Enter the admin token.</div>
<script>
(function(){
const $=s=>document.querySelector(s);let tok='',tab='pending';
try{tok=sessionStorage.getItem('tok')||''}catch(e){}
$('#tok').value=tok;
const el=(tag,cls,text)=>{const e=document.createElement(tag);if(cls)e.className=cls;if(text!=null)e.textContent=text;return e};
async function act(id,a){const r=await fetch('/v1/admin/setups/'+encodeURIComponent(id)+'/'+a,{method:'POST',headers:{authorization:'Bearer '+tok}});if(!r.ok){alert((await r.json()).error)}load(tab)}
async function load(t){tab=t;document.querySelectorAll('[data-tab]').forEach(b=>b.classList.toggle('on',b.dataset.tab===t));
 const list=$('#list');list.textContent='Loading…';
 const r=await fetch('/v1/admin/'+t,{headers:{authorization:'Bearer '+tok}});const d=await r.json();
 if(!r.ok){list.textContent=d.error||String(r.status);return}
 const items=d[t];list.textContent='';if(!items.length){list.textContent=t==='pending'?'Nothing waiting.':'Nothing published yet.';return}
 for(const s of items){const c=el('div','card');c.append(el('b',null,(s.game||'ff7').toUpperCase()+' · '+s.name),' ',el('span','dim',new Date(s.created*1000).toLocaleString()+' · app '+s.app+' · used '+s.uses+' · votes '+s.votes));
  c.append(el('div',null,s.description));const ol=el('ol','dim');
  for(const m of s.mods){const o=Object.keys(m.options).length?' ('+JSON.stringify(m.options)+')':'';ol.append(el('li',null,m.name+o))}
  c.append(ol);
  const btn=(label,a)=>{const b=el('button',null,label);b.addEventListener('click',()=>act(s.id,a));c.append(b)};
  if(t==='pending'){btn('Publish','approve');btn('Reject','reject')}else btn('Take down','remove');
  list.append(c)}}
$('#save').addEventListener('click',()=>{tok=$('#tok').value.trim();try{sessionStorage.setItem('tok',tok)}catch(e){}load('pending')});
document.querySelectorAll('[data-tab]').forEach(b=>b.addEventListener('click',()=>load(b.dataset.tab)));
if(tok)load('pending');
})();
</script></body></html>`;
