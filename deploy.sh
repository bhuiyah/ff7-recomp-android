#!/usr/bin/env bash
# deploy.sh: puts the community setups server on your Cloudflare account, start to finish.
# Your only step: a browser tab opens -> sign in -> Allow (and, on a brand-new account,
# pick a workers.dev subdomain when asked). Safe to run again: it reuses what is there.
#   usage: bash deploy.sh
set -euo pipefail
cd "$(dirname "$0")"
W=(npx --yes wrangler@4.162.0)

command -v node >/dev/null    || { echo "Node.js is needed first: brew install node   (or https://nodejs.org)"; exit 1; }
node -e 'const [a,b]=process.versions.node.split(".").map(Number); process.exit(a>22||(a===22&&b>=12)?0:1)'   || { echo "Node.js 22.12 or newer is needed (you have $(node -v)): brew install node  (or the LTS installer from https://nodejs.org)"; exit 1; }
command -v openssl >/dev/null || { echo "openssl is needed (it comes with macOS)"; exit 1; }

echo "== 1/5 Cloudflare sign-in"
# (read the whole answer first: with pipefail, "| grep -q" stopping early made the check fail)
who="$("${W[@]}" whoami 2>&1 || true)"
if ! printf '%s' "$who" | grep -q "You are logged in"; then "${W[@]}" login; fi
who="$("${W[@]}" whoami 2>&1 || true)"
printf '%s' "$who" | grep -q "You are logged in" || { echo "Not signed in to Cloudflare; run: npx wrangler@4.162.0 login"; exit 1; }
echo "signed in"

db_id() {
  "${W[@]}" d1 list --json 2>/dev/null | node -e '
    let s = ""; process.stdin.on("data", d => s += d).on("end", () => {
      try { const d = JSON.parse(s).find(x => x.name === "ff7recomp-community"); process.stdout.write(d ? d.uuid : ""); }
      catch (e) { process.stdout.write(""); } });'
}

echo "== 2/5 Database"
id="$(db_id)"
if [ -z "$id" ]; then "${W[@]}" d1 create ff7recomp-community; id="$(db_id)"; fi
[ -n "$id" ] || { echo "Could not create or find the database ff7recomp-community."; exit 1; }
sed -i.bak "s/^database_id = \"[^\"]*\"/database_id = \"$id\"/" wrangler.toml && rm -f wrangler.toml.bak
echo "database $id"

echo "== 3/5 Tables"
"${W[@]}" d1 execute ff7recomp-community --remote --file schema.sql --yes
echo "tables ready"

echo "== 4/5 Deploy"
out="$("${W[@]}" deploy 2>&1 | tee /dev/stderr || true)"
if printf '%s' "$out" | grep -q "register a workers.dev subdomain"; then
  echo
  echo "A new Cloudflare account needs a workers.dev subdomain first: open the dashboard link above"
  echo "(Workers > onboarding), pick a name, then run this script again."
  exit 1
fi
url="$(printf '%s\n' "$out" | grep -oE 'https://[A-Za-z0-9.-]+\.workers\.dev' | head -1)"
[ -n "$url" ] || { echo "Deployed, but no workers.dev address was printed (see above)."; exit 1; }

echo "== 5/5 Secrets"
have="$("${W[@]}" secret list 2>/dev/null || true)"   # (a variable, not a pipe: see step 1)
if ! printf '%s' "$have" | grep -q '"SALT"'; then
  openssl rand -hex 32 | "${W[@]}" secret put SALT >/dev/null
  echo "SALT set (random, never shown)"
fi
if ! printf '%s' "$have" | grep -q '"ADMIN_TOKEN"'; then
  tok="$(openssl rand -hex 32)"
  printf '%s' "$tok" | "${W[@]}" secret put ADMIN_TOKEN >/dev/null
  echo
  echo "Your admin password for the review page (save it now, e.g. in your password manager;"
  echo "it is not shown again, and never send it to anyone):"
  echo "    $tok"
fi

echo
echo "Check: $(curl -s "$url/v1/setups?game=ff7" || echo 'not answering yet, try again in a minute')"
echo
echo "Done. Server:       $url"
echo "     Review page:   $url/admin"
echo "Send the server address (not the password) to the FF7Recomp session."
