# Client IP (`skeleton.web.client-ip`)

Rate limits, the Redis rate limit, and the anonymous idempotency scope all need "who is calling". They no longer read
`request.remoteAddr`; they ask `ClientIps` (platform), which applies one explicit rule.

## Read this first — the default is spoofable

`ForwardedHeaderFilter` is on by default (`skeleton.web.forwarded-headers.enabled`) so redirects and links see the proxy's scheme and host.
The same filter **overwrites `remoteAddr`** from `X-Forwarded-For` / `Forwarded: for=…`. With no client-IP mode set, a caller that
connects directly can send `X-Forwarded-For: <any address>` and pick its own rate-limit key (proved in `ClientIpChainTest`).
Behind a proxy that same behaviour is what currently shows the real client, so **the default did not change**:
unset keeps `remoteAddr` as the servlet layer reports it, and the app logs a WARN at startup. A public service must set a mode.

## Modes

```yaml
skeleton:
  web:
    client-ip:
      mode: proxy                     # direct | proxy | cloudflare | edge-secret   (unset = legacy, see above)
      trusted-proxies: ["127.0.0.0/8", "::1/128"]   # peers whose forwarding headers are believed
      # edge-secret-sha256: ["<64 hex>"]            # edge-secret only: SHA-256 of the origin secret, one or two
      # origin-auth-header: X-Origin-Auth           # edge-secret only: header names (defaults shown) -
      # client-ip-header: CF-Connecting-IP          #   change them only when the edge is not Cloudflare
      # country-header: CF-IPCountry
```

| mode | use when | client is |
|---|---|---|
| `direct` | nothing sits in front of the app | the socket peer; no header is read |
| `proxy` | a reverse proxy you run (Caddy, nginx) appends to `X-Forwarded-For` | walk `X-Forwarded-For` right to left, skip trusted hops, first untrusted address wins; entries that are not IPs stop the walk (no DNS) |
| `cloudflare` | only Cloudflare reaches the origin (Tunnel with a private origin port, or an origin that verifies the zone's client certificate) | `CF-Connecting-IP` from a trusted peer; missing/garbage falls back to the `proxy` rule |
| `edge-secret` | the origin has a public address (Cloud Run) and an edge you run (a Cloudflare Worker) is the only caller that knows a secret | `CF-Connecting-IP` from a request whose `X-Origin-Auth` hashes to one of `edge-secret-sha256`; every other request gets `403` |

In `cloudflare` mode the trusted peer's `CF-IPCountry` (two letters; `XX` and `T1` are no country) is also read - `ClientAddress.country`, which the payment module uses to decide the provider and the refund rules. In `edge-secret` mode the country header is read the same way, but only from a request with a valid origin secret (below). In `direct`, `proxy` and unset modes the header is not believed (anyone could send it).

Headers are only read when the socket peer is inside `trusted-proxies`. A Cloudflare-range address alone is **not** trusted
(Workers `connect()` and WARP reach any origin from Cloudflare addresses). With `cloudflare`/`proxy` and an empty
`trusted-proxies` the app refuses to start; so does an entry that is not an IP/CIDR.

### `edge-secret`

The socket peer and `trusted-proxies` are not looked at (a public origin has no fixed proxy peer). Instead the same `ClientIpFilter` is the gate:

- `X-Origin-Auth` is hashed with SHA-256 and compared in constant time with the one or two lower-case hex entries of `edge-secret-sha256` (two = both accepted while the secret rotates). It must be present exactly once, non-blank, and at most 8192 characters (longer is rejected without hashing); anything else is `403` with the usual error body. The header value and its hash never reach the response or the logs.
- A valid secret makes `CF-Connecting-IP` and `CF-IPCountry` believed, by the same rules as `cloudflare`; a missing or garbage `CF-Connecting-IP` falls back to the peer address.
- The three header names are `origin-auth-header` (default `X-Origin-Auth`), `client-ip-header` (default `CF-Connecting-IP`) and `country-header` (default `CF-IPCountry`). Leave them alone behind the Cloudflare Worker. An edge that is not Cloudflare (your own nginx, a load balancer) sets its own names instead of impersonating Cloudflare - and sometimes it cannot use Cloudflare's names at all: when the origin's hostname is itself proxied by Cloudflare, Cloudflare rejects a request that arrives from a non-Cloudflare edge already carrying `CF-Connecting-IP`. Once renamed, the Cloudflare names are not read at all. They apply to `edge-secret` only - `cloudflare` mode always reads Cloudflare's headers. Each name must be an HTTP token (RFC 7230) and the three must differ (ignoring case); a blank, malformed or repeated name fails startup, naming the property. Responses that vary by country use the configured name in `Vary` (catalog).
- Modules may exempt an exact **POST** path with an `EdgeSecretExemptPaths` bean (job-queue-jdbc exempts `skeleton.job-queue.wake.path`: the platform calls it directly, `X-Wake-Secret` authenticates it). An exempt request passes without the secret, but its CF headers are **not** believed. `GET`/`HEAD /health` is always exempt the same way — the platform's startup probe may call it without headers (Cloud Run's default probe is a TCP check, `startup_probe: http` is opt-in; the edge Worker already forwards it publicly).
- The app refuses to start when the mode is `edge-secret` and `edge-secret-sha256` is empty, has more than two entries, or an entry is not 64 lower-case hex characters. The message names the property only.

The edge does not have to be Cloudflare. Your own proxy (nginx on Cloud Run, say) can be the edge if it overwrites the secret, client-IP and country headers on every request and clears the forwarding headers clients may send; the contract and a sketch are in `docs/deploy-cloudrun.md` section 7.

The rate-limit key (`ClientAddress.limitKey`) is the address, and for IPv6 the `/64` prefix — rotating addresses inside one
subnet is one client. `ClientAddress.ip` is the exact address (audit logs, captcha `remoteip`).
IPv6 text is always the **canonical compressed form** (RFC 5952: `::1`, `2001:db8::5`, key `2001:db8:1:2::/64`) — never the servlet container's expanded `0:0:0:0:0:0:0:1` — so the session list, audit rows and limit keys agree. Rows stored by an earlier build keep the old text.

## How it works

When a mode is set, `ClientIpFilter` runs **before** `ForwardedHeaderFilter` (order `HIGHEST_PRECEDENCE`), resolves the client once
from the untouched socket peer and headers, and stores it in a request attribute. `ClientIps.of(request)` reads that attribute.
Code that still reads `request.remoteAddr` after the filter chain sees the rewritten value — use `ClientIps`.

The three skeleton call sites go through it: platform `ClientIpRateLimitKeyResolver`, `redis-rate-limit`
`PrincipalAwareRateLimitKeyResolver` (`ip:<limitKey>`), `idempotency` `PrincipalIdempotencyScopeResolver` (`anonymous:<limitKey>`).
Replace the `ClientIps` bean to change the rule for all of them.

## Platform-side items (not fixable in the app)

These came out of the second security review; they are the homeserver platform's to change.

1. **The trusted range is the whole docker subnet.** The platform injects `<PREFIX>_CLIENT_IP_TRUSTED_PROXIES` = the subnet(s) of the docker network the app shares with Caddy
   (`join(",", local.web_subnets)`). Any other container on that `web` network is a "trusted proxy" for this app and can choose the client address it reports
   (`X-Forwarded-For`, or `CF-Connecting-IP` in `cloudflare` mode). The app cannot tell Caddy from a neighbour inside one subnet. Fix on the platform: give each app a network that only Caddy
   and that app join, or trust Caddy's fixed address (`/32`) instead of the subnet.
2. **`CF-Connecting-IP` is believed in `cloudflare` mode whenever the peer is trusted - including requests that did not come through the tunnel.** The platform Caddy site is a bare
   `reverse_proxy` (reviewer's reading of the platform's `caddy.tf`; that file is not in the checkout this was written against, so it is **not re-verified here**): a client that reaches Caddy off-tunnel (tailnet, LAN, a published port) can send its own `CF-Connecting-IP` and Caddy forwards it, so
   every per-IP limit can be rotated by that client. Fix on the platform: on every listener that is **not** the cloudflared tunnel, strip the header
   (`header_up -CF-Connecting-IP`), or only accept it from the tunnel listener.
3. The names the platform injects are `<PREFIX>_CLIENT_IP_MODE` / `<PREFIX>_CLIENT_IP_TRUSTED_PROXIES` (no `WEB_`, lower-case values, comma separated CIDRs) - see `docs/deploy.md` section 3.
   The apps alias them in `application.yml`; `ClientIpPlatformEnvTest` fails when `infra/modules/app-docker/app.tf` (if the homeserver checkout is above this repo) and the apps drift apart.
