# Kuboard v4 · LDAP webhook example

[![ci](https://github.com/eip-work/kuboard-v4-ldap-example/actions/workflows/ci.yml/badge.svg)](https://github.com/eip-work/kuboard-v4-ldap-example/actions/workflows/ci.yml)

A reference implementation of Kuboard v4's **external user repository (webhook)** that translates the
three webhook endpoints into LDAP queries. Point Kuboard at it and your LDAP / Active Directory accounts
can sign in to Kuboard with their existing passwords.

> This repository is **only** the webhook service plus a demo stack. Kuboard itself lives at
> <https://github.com/eip-work/kuboard>. Chinese docs: [README.zh-CN.md](./README.zh-CN.md).

---

## What it is

Kuboard never stores LDAP passwords. On every sign-in it `POST`s the username and password to the URL
you configure; this service binds to the directory with those credentials and answers with a status code.
Kuboard keeps a local user row (MFA binding, user-group bindings) but **no password**.

```
browser ──login──▶ Kuboard ──POST {url}──────────────────────▶ this service ──bind──▶ LDAP
                     │  ├──GET {url}?pageNum=&pageSize=…─────▶   (same base URL)   ──search──▶ LDAP
                     │  └──GET {url}/{username}──────────────▶
                     └── local row: MFA / user groups (never the password)
```

### The three SPI endpoints

All three live under the same base URL (`/api/kuboard/example/ldap-users` by default):

| Method | Path | Called when | Success response |
| --- | --- | --- | --- |
| `POST` | `{base}` | a user signs in | `{"code":0,"message":"ok"}` |
| `GET` | `{base}?pageNum=1&pageSize=20&username=` | Kuboard opens **Users** (paginated list / search) | `{"code":0,"data":{"list":[…],"pageNum":1,"pageSize":20,"total":2}}` |
| `GET` | `{base}/{username}` | Kuboard resolves a single user (login details, group-based authorization) | `{"code":0,"data":{…}}` |

### Return codes

Business results are always **HTTP 200** with a `code` field — Kuboard does not parse the body of a
non-2xx response. The only exception is an HMAC failure (HTTP 401, see [Security](#security)).

| `code` | Meaning | Kuboard behaviour | Used by |
| --- | --- | --- | --- |
| `0` | success | sign-in / list works | all three |
| `1` | authentication failed | "wrong username or password" | `POST` (also for **unknown users**, so the login page cannot be used to enumerate accounts) |
| `2` | user not found | rejected; shown as wrong credentials when `hideUserNotFoundExceptions=true` | `GET /{username}` |
| `3` | server error | gateway error; details are only in the service log | all three |

A `GET /{username}` for an unknown user returns `2`; a `POST` for the same user returns `1` on purpose.

### What the service returns per user

| Field | Source (default) | Notes |
| --- | --- | --- |
| `username` | `uid` | the login name |
| `fullName` | `cn` | "Full Name" column |
| `email` | `mail` | "Email" column |
| `groups` | reverse search on `member` / `uniqueMember`, or `memberOf` | shown as "External Groups"; **grants no permission by itself** |
| `createTime` | `createTimestamp` | "Create Time" column |

`total` is the real number of matches unless the directory has more entries than
`LDAP_MAX_RESULTS` (default 1000): then the list is truncated and the response carries
`X-Kuboard-Truncated: true` — `total` is only a lower bound in that case. Kuboard ignores the
header (it reads the body only); it exists so that operators and third-party callers can tell
"the directory has more users" from "this is everyone".

`total` is the real number of matches and `pageNum` is honoured, so paging the user list works with
directories that have more users than one page.

---

## Quick start

Requirements: Docker with Compose v2 (`docker compose version`), and a registry you can pull from.

```bash
git clone https://github.com/eip-work/kuboard-v4-ldap-example.git
cd kuboard-v4-ldap-example

cp .env.example .env        # optional: change ports / passwords / image mirrors
docker compose up -d        # first run builds the sample image
docker compose ps           # openldap / db / kuboard-ldap-example report (healthy)
```

Four containers are started:

| Service | Purpose | Reachable at |
| --- | --- | --- |
| `openldap` | demo directory, seeded from [`ldap/init-users.ldif`](./ldap/init-users.ldif) | `127.0.0.1:1389` (host, for `ldapsearch` only) |
| `kuboard-ldap-example` | this service (Compose alias `ldap-example`) | `127.0.0.1:18080` (host) / `ldap-example:9090` (containers) |
| `db` | MariaDB for Kuboard, seeded from [`db/init.sql`](./db/init.sql) | internal only |
| `kuboard` | Kuboard v4 | <http://localhost:8000> |

Kuboard has no container healthcheck in this compose file; readiness means
`curl -s -o /dev/null -w '%{http_code}' http://localhost:8000/api/anonymous.kuboard.cn/v4/branding` → `200`
(first start initialises the database and can take a minute).

Demo accounts: `user01` / `password1`, `user02` / `password2`, both members of `test-group`.

### 1. Configure the webhook in Kuboard

1. Open <http://localhost:8000> and sign in with `admin` / `Kuboard123` (built-in user repository).
2. Go to **System Administration → Settings → System Settings → User Authentication Settings** and
   scroll to the **External User Repository** card at the bottom.
3. Turn on **Enable External User Webhook**.
4. Enter the address **from Kuboard's point of view**:
   `http://ldap-example:9090/api/kuboard/example/ldap-users`
   (do not use `localhost` — the request is made by the Kuboard **server**, not by your browser).
5. Click **Save**.

### 2. Sign in with an LDAP account

1. Sign out (**avatar → Sign out**).
2. On the login page, set **User Source → Webhook user repository**.
3. Sign in with `user01` / `password1`.

### 3. Grant permissions

A webhook user has no permissions until it is bound to a user group that has roles:

1. **System Administration → Users and Roles → Users**, switch the **Source** dropdown to
   **Webhook user repository** — you should see `user01` / `user02`.
2. Open `user01` → **Bound Groups** → **Add user-group binding**.
3. Pick a group that already has roles (create one under **Users and Roles → User Groups** if needed)
   and save.

The external group `test-group` is only *displayed*; Kuboard matches it with a local user group of the
same name — it never creates groups for you.

---

## Connect your own directory

Everything below is a configuration item (`application.yaml` → environment variable); no code change is
needed for a standard OpenLDAP or Active Directory.

### Connection

| Variable | Default | Meaning |
| --- | --- | --- |
| `LDAP_URL` | `ldap://localhost:1389` | URL(s) of the directory; use `ldaps://…:636` for TLS |
| `LDAP_USERNAME` | `cn=admin,dc=kuboard,dc=cn` | bind account (use a **read-only** account) |
| `LDAP_PASSWORD` | `Kuboard123` | bind password |
| `LDAP_BASE` | `ou=users,dc=kuboard,dc=cn` | subtree that contains the users |
| `LDAP_CONNECT_TIMEOUT_MS` | `3000` | JNDI connect timeout — without it an unreachable directory hangs the login for 30 s |
| `LDAP_READ_TIMEOUT_MS` | `5000` | JNDI read timeout |

### Queries

| Variable | Default | Meaning |
| --- | --- | --- |
| `LDAP_USER_FILTER` | `(&(objectClass=inetOrgPerson)(uid=%s))` | exact lookup (sign-in, `GET /{username}`) |
| `LDAP_USER_SEARCH_FILTER` | `(&(objectClass=inetOrgPerson)(uid=*%s*))` | substring search from the user list |
| `LDAP_LIST_ALL_FILTER` | `(objectClass=inetOrgPerson)` | empty search term |
| `LDAP_MAX_RESULTS` | `1000` | hard cap on entries fetched per search |
| `LDAP_MAX_PAGE_SIZE` | `200` | `pageSize` is clamped to this value |

### Groups

| Variable | Default | Meaning |
| --- | --- | --- |
| `LDAP_GROUP_SEARCH_BASE` | *(empty)* | **absolute** DN of the group subtree. Empty = derive `ou=groups,<suffix>` from `LDAP_BASE`; if that fails, reverse group lookup is disabled (users simply have no groups) |
| `LDAP_GROUP_FILTER` | `(\|(member=%s)(uniqueMember=%s))` | reverse lookup filter; every `%s` becomes the escaped user DN |
| `LDAP_GROUP_NAME_ATTRIBUTE` | `cn` | attribute the group name is read from |
| `LDAP_GROUP_SOURCE` | `auto` | `auto` = group attribute first, reverse lookup when empty; `attribute` = only `memberOf`; `reverse` = only reverse lookup; `none` = no groups |

### Attributes

| Variable | Default | Meaning |
| --- | --- | --- |
| `LDAP_ATTR_USERNAME` | `uid` | login name attribute |
| `LDAP_ATTR_FULL_NAME` | `cn` | full-name attribute |
| `LDAP_ATTR_EMAIL` | `mail` | email attribute |
| `LDAP_ATTR_GROUPS` | `memberOf` | group attribute (unused in reverse mode; empty = skip) |
| `LDAP_ATTR_CREATE_TIME` | `createTimestamp` | creation-time attribute |

### Switching to Active Directory

| Variable | OpenLDAP (default) | Active Directory |
| --- | --- | --- |
| `LDAP_URL` | `ldap://openldap:389` | `ldaps://dc01.corp.example.com:636` |
| `LDAP_USERNAME` | `cn=admin,dc=kuboard,dc=cn` | `svc-kuboard@corp.example.com` (UPN) or the read-only account DN |
| `LDAP_BASE` | `ou=users,dc=kuboard,dc=cn` | `ou=Employees,dc=corp,dc=example,dc=com` |
| `LDAP_GROUP_SEARCH_BASE` | empty (derived) | `ou=Groups,dc=corp,dc=example,dc=com` |
| `LDAP_USER_FILTER` | default | `(&(objectClass=user)(sAMAccountName=%s))` |
| `LDAP_USER_SEARCH_FILTER` | default | `(&(objectClass=user)(sAMAccountName=*%s*))` |
| `LDAP_LIST_ALL_FILTER` | default | `(objectClass=user)` |
| `LDAP_ATTR_USERNAME` | `uid` | `sAMAccountName` |
| `LDAP_ATTR_FULL_NAME` | `cn` | `displayName` |
| `LDAP_ATTR_EMAIL` | `mail` | `mail` |
| `LDAP_ATTR_GROUPS` | `memberOf` | `memberOf` |
| `LDAP_ATTR_CREATE_TIME` | `createTimestamp` | `whenCreated` |
| `LDAP_GROUP_SOURCE` | `auto` | `attribute` (AD `memberOf` is complete; the primary group is still an exception) |

### Three things people get wrong

1. **`%s`, not `{0}`.** The placeholder is filled with a filter-escaped value (`LdapEncoder.filterEncode`).
   `{0}` collides with Spring's `${…}` default-value syntax and is passed through literally.
2. **Quote values that contain `& | ( ) *`.** In Compose / shell,
   `LDAP_USER_FILTER: (&(objectClass=user)(sAMAccountName=%s))` must be a quoted string
   (`'…'` or `"…"`), otherwise the shell or YAML will eat the parentheses.
3. **`LDAP_GROUP_SEARCH_BASE` may be left empty** when your user subtree is `ou=users,…` and the groups
   live in `ou=groups,…` under the same suffix. Set it explicitly otherwise (an absolute DN is safest).
   Changing the filter to `sAMAccountName` without changing `LDAP_ATTR_USERNAME` is the other classic
   mistake: the filter finds the entry, then the mapper reads a non-existent attribute and returns `null`.

---

## Security

The webhook receives **plaintext passwords** (that is the protocol). Treat it as a credential-handling
component:

- Run it behind **HTTPS** (ingress / reverse proxy) whenever it crosses a network boundary, and restrict
  source IPs to the Kuboard servers.
- Bind to LDAP with a **read-only** service account — the service only reads users and groups.
- This example publishes LDAP and the webhook on `127.0.0.1` only. Do not expose port 1389/389 to a
  network: the demo password is weak by design and LDAP itself is unencrypted here.
- **HMAC signing** (optional, recommended in production): set the same secret on both sides.
  - Kuboard: `webhookSharedSecret` in system config `00000000500` (not exposed in the UI yet):
    `PUT /api/config.kuboard.cn/v4/system-config/00000000500`.
  - This service: `KUBOARD_WEBHOOK_SHARED_SECRET=…`.
  - Once set, `POST` requests must carry `X-Kuboard-Webhook-Signature: sha256=<hex>` computed over the
    **raw request body bytes**; a missing or wrong header gets **HTTP 401** (fail-closed). Responses
    then carry `X-Kuboard-Webhook-Response-Signature` (same format). The two `GET` endpoints are not signed.
  - Compute it by hand (the body must be byte-identical to what is sent, no extra newline):

    ```bash
    SECRET='s3cr3t'
    BODY='{"username":"user01","password":"password1"}'

    # openssl
    SIG="sha256=$(printf '%s' "$BODY" | openssl dgst -sha256 -hmac "$SECRET" -r | cut -d' ' -f1)"

    # python3
    SIG="sha256=$(printf '%s' "$BODY" | python3 -c 'import hmac,hashlib,sys;print(hmac.new(b"s3cr3t",sys.stdin.buffer.read(),hashlib.sha256).hexdigest())')"

    curl -s -X POST http://localhost:18080/api/kuboard/example/ldap-users \
      -H 'Content-Type: application/json' \
      -H "X-Kuboard-Webhook-Signature: $SIG" \
      --data-binary "$BODY"
    ```
- **Disable Swagger/OpenAPI in production**: set `SPRINGDOC_API_DOCS_ENABLED=false` and
  `SPRINGDOC_SWAGGER_UI_ENABLED=false` (the sample ships it enabled for convenience).
- **Known limits**: nested groups are not expanded (a group inside a group is not flattened); one search
  returns at most `LDAP_MAX_RESULTS` entries; the service does not cache, so a password change in LDAP is
  effective immediately.

---

## MFA, user groups, deletion

- **MFA**: webhook users support Kuboard's MFA. After the first successful sign-in Kuboard creates a
  **local** row (no password) that holds the MFA binding; an administrator can reset it from
  **Users and Roles → Users → (expand the row) → Reset MFA**. If the directory already performs MFA,
  prefer OIDC single sign-on instead of stacking a second factor.
- **User groups**: `groups` returned by this service are shown as *External Groups* in the user list.
  They grant permissions only when a Kuboard user group **with the same name** exists and has roles bound.
  Kuboard never creates user groups from webhook data.
- **Deletion**: deleting a webhook user in Kuboard removes only the local row (MFA binding, user-group
  bindings). The LDAP account is untouched, and the row is recreated at the next login / list query.

---

## Operations and troubleshooting

Health probe: `GET /actuator/health` returns `{"status":"UP"}` as long as the process is alive.
Directory availability is **not** part of it (`management.health.ldap.enabled=false`): a directory outage
makes individual requests return `code=3` instead of making the container restart.

| Symptom | Likely cause | What to do |
| --- | --- | --- |
| No **Webhook user repository** option on the login page | "Enable External User Webhook" is off, or the page was not saved | Check **User Authentication Settings** and save again |
| Login always says the username or password is wrong | webhook unreachable, or credentials actually rejected | On the **Kuboard server**, `curl -X POST <url> -H 'Content-Type: application/json' -d '{"username":"user01","password":"password1"}'` and look at `code` |
| Login reports a **gateway error / 502** | the service returned `code=3` (directory unreachable, bad filter, timeout) | `docker compose logs kuboard-ldap-example` — details are deliberately not returned to the browser |
| The user list is empty | the **Source** dropdown is still on the built-in repository | Switch **Source → Webhook user repository**; the list is fetched live on every page load |
| Paging does not work (only page 1 is visible) | an image built before the pagination fix | Rebuild the image (`docker compose up -d --build`); check `curl '…?pageNum=2&pageSize=1'` differs from page 1 |
| External groups are empty | `LDAP_GROUP_SEARCH_BASE` cannot be derived, or `LDAP_GROUP_SOURCE` is wrong | Set `LDAP_GROUP_SEARCH_BASE` explicitly; verify with `ldapsearch -b <groups> '(member=<user dn>)' cn` |
| **401** in the service log but Kuboard only shows **502** | `KUBOARD_WEBHOOK_SHARED_SECRET` and `webhookSharedSecret` differ | Make them identical; the log line is `webhook signature verification failed (remote body length=…)` |
| `GET /user01` returns `2` while `user01` exists | the user's RDN is `cn=…` but `LDAP_ATTR_USERNAME` / filter say `uid` (or vice versa) — the sample searches by attribute, not by RDN | Align the filter, `LDAP_ATTR_USERNAME` and `LDAP_BASE` with the real entry (the demo data uses `uid=…`) |

Useful commands:

```bash
# the three endpoints, without Kuboard
B=http://localhost:18080/api/kuboard/example/ldap-users
curl -s -X POST "$B" -H 'Content-Type: application/json' -d '{"username":"user01","password":"password1"}'
curl -s "$B?pageNum=1&pageSize=20"
curl -s "$B/user01"

# protocol smoke test (authentication / injection / single user / paging / information leaks)
BASE_URL=http://localhost:18080 bash scripts/smoke-test.sh   # -> SMOKE TEST PASSED

# directory contents
docker compose exec openldap ldapsearch -x -D 'cn=admin,dc=kuboard,dc=cn' -w Kuboard123 \
  -b 'dc=kuboard,dc=cn' '(objectClass=inetOrgPerson)' uid cn mail
```

`scripts/smoke-test.sh` is the regression gate for this repository: against an image built before the
protocol fixes it fails (unknown user returned `2`, empty/missing password returned `3`, filter injection
returned HTTP 500, `GET /{username}` always failed, `total` was the page size, errors leaked LDAP
messages). It must print `SMOKE TEST PASSED` on the current code — that is exactly what CI runs.

Ready-made requests (including HMAC and injection cases) live in [`http/requests.http`](./http/requests.http).

Two scripts make up the verification gate, and both run in CI:

| Script | Layer | What it proves |
| --- | --- | --- |
| [`scripts/smoke-test.sh`](./scripts/smoke-test.sh) | L2 protocol smoke | authentication / injection / paging / no information leaks, against a running instance |
| [`scripts/kuboard-contract.sh`](./scripts/kuboard-contract.sh) | L3 contract emulation | byte-exact simulation of Kuboard's three SPI calls: HMAC over the **raw request bytes**, response signature over the **final response bytes**, `GET ?username=` → `list[0]`, codes 0/1/2/3, and that the body survives Kuboard's default `ObjectMapper` (no unknown fields, no explicit nulls) |

```bash
BASE_URL=http://localhost:18080 bash scripts/kuboard-contract.sh
BASE_URL=http://localhost:18080 SHARED_SECRET=s3cr3t \
  LDAP_CONTAINER="$(docker compose ps -q openldap)" bash scripts/kuboard-contract.sh
```

### Releasing

`git tag v4.3.6.0 && git push origin v4.3.6.0` (or *Run workflow* with a `version` input) makes CI:

1. `mvn verify` (unit + protocol tests);
2. build once and push the **same image** to both registries, tag `v4.3.6.0` **and** `:v4`:

   | Registry | Image | Role |
   | --- | --- | --- |
   | Docker Hub | `eipwork/kuboard-v4-ldap-example` | **canonical source** — `docker-compose.yaml`, `.env.example`, `build.sh`, this README and downstream integration environments all reference it |
   | GHCR | `ghcr.io/eip-work/kuboard-v4-ldap-example` | mirror (public packages are free; useful when Docker Hub is unreachable) |

   Both are stamped with `org.opencontainers.image.revision=$GITHUB_SHA`;
3. pull the **canonical** (Docker Hub) image (`--no-build`), assert its `revision` label matches the
   commit (`scripts/assert-image-revision.sh`) **and that the published tag is a real multi-arch
   index containing `linux/amd64` + `linux/arm64`** (`scripts/assert-multiarch.sh`), then run
   `smoke-test.sh` **and** `kuboard-contract.sh` against it.

The job **fails** when `DOCKERHUB_USERNAME` / `DOCKERHUB_TOKEN` repository secrets are missing:
publishing only to GHCR would recreate exactly the drift this pipeline exists to prevent (every
document and hook points at Docker Hub). Create the token at
<https://hub.docker.com/settings/security> (Read & Write) with an account that can push
`eipwork/kuboard-v4-ldap-example`.

A missing `platforms:` input on `docker/build-push-action` is invisible on the runner: it builds
only `linux/amd64`, `docker pull` works and every gate still passes — the regression surfaces only
for arm64 users (and on the tag page). Hence the explicit index assertion in step 3.

Step 3 is the point: an image tag is not evidence of what is inside it. This repository once
shipped a `:v4` that was a year older than the code, which silently turned every downstream
verification into a "test of the old build". Gate the artifact, not the source tree.

---

## Development

```bash
# unit + protocol tests: uses an embedded UnboundID LDAP server, no Docker required
mvn -B clean verify

# run locally against the demo directory (or any LDAP you can reach)
mvn -B -DskipTests package
LDAP_URL=ldap://localhost:1389 java -jar target/kuboard-v4-ldap-example-0.0.1-SNAPSHOT.jar

# container image
docker build -t eipwork/kuboard-v4-ldap-example:v4 .

# build script (tags :<version> and :v4)
./build.sh                                   # local platform only
./build.sh v4.3.4.0 --platform=linux/arm64   # one explicit platform
./build.sh v4.3.4.0 --push                   # multi-arch build + push (needs buildx)
./build.sh v4.3.4.0 --push --dry-run         # print the command only
BUILD_NETWORK=host ./build.sh                # when the default bridge has no DNS
```

Layout:

```
src/main/java/cn/kuboard/
├── example/user/repository/       # Spring Boot entry point + controller (HTTP adapter)
├── service/                       # LDAP queries, user mapper, group resolution
├── config/LdapProperties.java     # ldap.* configuration
├── web/                           # HMAC verifier, exception handler
├── util/GeneralizedTime.java      # RFC 4517 time parsing
└── webhook/                       # verbatim copy of Kuboard's SPI contract
```

> `src/main/java/cn/kuboard/webhook/**` is a **copy** of the upstream `kuboard-webhook` module (it is not
> published to Maven Central). Do not change those files here: change the contract upstream first, then
> re-copy. The HTTP behaviour they describe is what Kuboard actually calls.

CI (`.github/workflows/ci.yml`) runs two jobs: `verify` (`mvn -B verify` + `docker build`) and `smoke`
(`docker compose up -d --build openldap kuboard-ldap-example` + `scripts/smoke-test.sh`). The Kuboard
container is intentionally not started in CI — it is not needed to validate the protocol.

---

## Screenshots

Kuboard v4, external user repository configured against this sample. The UI may differ slightly between
releases; what matters is the path and the labels shown in the text above.

| | |
| --- | --- |
| **Login page** — User Source → Webhook user repository<br>![Login page with Webhook user repository selected](./docs/assets/01-login-user-source.png) | **Settings** — External User Repository card<br>![External User Repository settings](./docs/assets/02-settings-external-repo.png) |
| **Users** — Source = Webhook user repository<br>![Webhook user list](./docs/assets/03-users-webhook-list.png) | **Profile → Groups** — external group `test-group`<br>![Profile groups](./docs/assets/04-profile-groups.png) |

Authentication flow and screenshots for the Chinese UI are also documented at
<https://kuboard.cn/v4/user/ldap-webhook.html>.

---

## License

Apache-2.0 — see [LICENSE](./LICENSE).