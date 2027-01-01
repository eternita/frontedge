# Try a rule on last week's traffic — a how-to

Docs index: [doc-index.md](doc-index.md)

Two commands, as of 2.18.0, run your guard rules over the requests a node already served and logged:

- **`guard-replay`** takes a candidate `guard-rules.conf` and says, per rule, what it would have done - and what it
  would have refused that the node served, by visitor type.
- **`guard-suggest`** takes a set of requests and says what each of a row of `rate:` limits would have refused.

They use the node's own code - the same parser, the same evaluation, the same counters - on the log's clock. They read a
home's `conf/` and its request log, write nothing, and touch no running node. They answer in seconds what a dry run
answers in days. **They come before the dry run, not instead of it**: §5 is why.

## 1. Run it

On a node, from the unpacked bundle:

```bash
./bin/frontcache guard-replay --rules new-guard-rules.conf --log FRONTCACHE_HOME/logs --days 7
```

In the container:

```bash
docker exec my-frontcache /opt/frontedge-server/bin/frontcache guard-replay --rules /tmp/new-guard-rules.conf --log /opt/frontedge-server/FRONTCACHE_HOME/logs
```

On a laptop, with a copy of the node's `conf/` and `logs/` and any unpacked server bundle:

```bash
./bin/frontcache guard-replay --rules new-guard-rules.conf --log copy/logs --home copy
```

`--home` is the node whose rules these are. Its `conf/` decides how the file parses: a rule naming `edge-token` or
`cookie-hmac:` is refused on a node without the token or the secret, `client-type:` knows the types its `bots.conf`
declares, and `@files` and `@pages/` are read from it. In a copy the secrets can be placeholders of the same length.

`--log` takes files or directories, rolled `.zip` and `.gz` archives included. **One run is one node's log**: a limit
is counted per node, so replay each node's.

## 2. Read the report

A week of a small shop, and a file with a rate limit on its search:

```
health      | uri~^/fc-ping                              | allow
no-pass     | !cookie-hmac:fc_human ; uri~^/catalog/     | challenge presence
search-rate | uri~^/search ; rate:10/1m                  | reject:429 Too Many Requests
```

```
rules: new-guard-rules.conf - 5 loaded, the built-in ones included
log:   7 files, 2026-12-14 .. 2026-12-20, 161,985 lines read, 0 unreadable
       161,985 used (0 includes) · 0 the guard never saw · 0 outside the days
       address: resolved - what the rules used
       not in this log: cookies, headers other than the user agent, the edge token, the host and scheme of a request passed to the origin past the cache (direct)

rule          action              matched  clients  undecided  of the matched, the node had
uri-too-long  reject:414                0        0          0  -
bad-request   reject:400                0        0          0  -
health        allow                     0        0          0  -
no-pass       challenge presence        0        0     68,384  -
search-rate   reject:429           24,885       24          0  served 24,885

no-pass: undecided on !cookie-hmac:fc_human 68,384

would newly refuse: 24,885 requests of 24 clients - would be rejected 24,885
  by recorded visitor type:  guest 24,885 ("default" 24,885)
  top clients:
    198.51.100.23  8,165 req  "python-requests/2.31.0"  first 18ca4b66-…  last 4bf9d36e-…
    198.51.100.7  8,165 req  "python-requests/2.31.0"  first 993c2c7d-…  last 529ced98-…
    198.51.100.8  8,165 req  "python-requests/2.31.0"  first f8ce76ae-…  last 5e974944-…
    203.0.50.13  24 req  "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.3…"  first 1f965193-…  last e00fc908-…
would no longer refuse: 0 requests of 0 clients
windows: 3 alignments - would newly refuse 24,835 .. 24,885 requests; clients over 'search-rate' 24
```

Read it in this order:

1. **The lines that did not load.** A refused line leads the report and makes the exit status 2.
2. **The `address:` line.** `resolved` is what the rules really used. `header-derived` is a log from before 2.18.0: its
   address is the first forwarding header, which a client can write - see §4.
3. **Would newly refuse, by visitor type.** This is the line that stops a bad rule: a `bot-whitelisted … ("googlebot" …)`
   here is a search engine you were about to refuse. Then the top clients: three of these are a scraper, and the fourth is
   a browser. 21 of the 24 clients are people. The limit is too low.
4. **Undecided.** The log holds no cookies, so nobody can say whom `no-pass` would have challenged (§3).
5. **Windows.** A `rate:` window starts when the node did, which no log records. The run tries three starts and gives the
   range, where they differ.

The request ids are what `guard-lookup` and the log itself can be searched for. `--baseline old.conf` compares with that
file, replayed, instead of with what the node did. `--json` is the whole report as data, and `--hash-addresses` names
clients by a hash for a report that leaves your team (the hashes mean something within one report only).

**In a pipeline**, fail a deploy that would refuse a search engine:

```bash
./bin/frontcache guard-replay --rules guard-rules.conf --log logs --home copy --fail-on-new-refusals bot-whitelisted
```

It exits 3 when the file newly refuses a request of that type, 2 when a line does not load, 0 otherwise.

## 3. Undecided is not "no"

The request log holds the method, host, path, query, user agent, addresses, types, fingerprint and answer of a request. It
holds no cookie, no other header, and no edge token. A rule that asks about one of those is **undecided** on every line: it
does not match, as on a node where a condition has no answer, and the report counts it. A rule is never counted as matching
everyone because a cookie was "absent".

| undecided | because |
|---|---|
| `cookie:`, `cookie-hmac:`, `header:`, `edge-token`, `ext:` | not in the log, or a plugin's to answer |
| `rate:` and `pace:` with `key=header:` or `key=cookie:` | the same |
| `client-ip:@lists/…`, `ja4:@lists/…` | the list today is not the list then. `--lists now` reads it as it is |
| `host:` and `url~` on a `direct` line | a request passed to the origin past the cache is logged with the origin's url |
| `count-if=status:` before 2.18.0, `ja4` before 2.16.0 | the column did not exist |

Say what the log cannot, and it is said back at the top of the report. This supposes that nobody held a pass, the worst
case for people:

```bash
./bin/frontcache guard-replay --rules new-guard-rules.conf --log logs --assume 'cookie-hmac:fc_human=false'
```

Two counts are decided but **approximate**, and say so: `count-if=miss` counts every `dynamic` line, pages your origin never
lets the cache keep included, so it is an upper bound; `cost=origin-time` is read from the runtime column, the node's whole
time on the request.

## 4. Size a limit

`guard-suggest` reads the same log for a set of requests - a rule's conditions, without the `rate:`:

```bash
./bin/frontcache guard-suggest --log FRONTCACHE_HOME/logs --match 'uri~^/search' --window 1m
```

```
8,949 clients, 61,546 requests

window 1m
limit    clients over  requests refused  of those clients: guest
    1  3,290 .. 3,359  31,960 .. 32,032  3,294
    2      407 .. 443  27,563 .. 27,592  407
    3        52 .. 58  26,874 .. 26,879  52
    5              24  26,261 .. 26,274  24
   10              24  24,835 .. 24,885  24
   20        17 .. 22  22,094 .. 22,172  21
   30          5 .. 9  19,501 .. 19,539  9
   60               3  12,060 .. 12,078  3
  120               0                 0  -
per-client peak per window: p50 1 · p90 2 · p99 3 · p99.9 34 · max 110

suggested | uri~^/search ; rate:10/1m | reject:429 | dry-run
  10 is a guess - where the number of clients over stops falling. 10: 24 clients, 24,835 .. 24,885 requests; the next, 20: 17 .. 22 clients, 22,094 .. 22,172 requests.
```

**Read the curve; the guess is where to start looking.** At 10 a minute 24 clients are over, and §2 showed most of them to be
people opening filter after filter. At 60 there are 3, and they are the scraper: half its requests still get through, and
nobody else is refused. That is your choice to make, and no percentile makes it for you - a percentile of a week that holds
an attack is the attack's.

Give your limit, and the rule comes back with it. It always ends in `| dry-run`:

```bash
./bin/frontcache guard-suggest --log FRONTCACHE_HOME/logs --match 'uri~^/search' --window 10s,1m,10m --limit 60
```

`--key prefix`, `ip-ua` or `ja4` counts by something other than the address. `--counts miss` or `origin-time` counts what
the requests cost. For several nodes give `--log` once per node: each is reported, and the largest.

**Before 2.18.0 the log has the wrong address for this.** Its client column is the first forwarding header, while a rule
counts the address resolved through `front-cache.client-ip.trusted-proxies`. They agree behind a proxy that overwrites the
header, and differ exactly when a client forges it. Every line written since 2.18.0 has both.

## 5. What it does not say

It is printed with every report, and it is why the dry run stays the next step:

1. **The log is traffic under the old rules.** A client refused at its hundredth request went away or retried; this runs the
   new rules over what clients did then, not over what they would do.
2. **Nothing a plugin does**: no ban, no escalation, no presence pass, no `ext:` answer. Whether a challenged visitor would
   pass - or already held a pass, and would not be challenged - is in no log.
3. **Other nodes.** A log is one node's, and so is a limit: replay each node's log.
4. **A candidate `bots.conf`.** Visitor types are the ones the node recorded.
5. **Lines the node never wrote**: a logging config that drops them under load, or - before 2.14.0 - a request a guard rule
   answered.

So: **replay before the dry run, and the dry run before enforcing** ([guard-getting-started.md](guard-getting-started.md) §6).

## 6. When something does not work

| you see | it is |
|---|---|
| `no conf/frontcache.properties under …` | `--home` must be a `FRONTCACHE_HOME`, with its `conf/` |
| many `unreadable` lines | a log older than 2.10.0, another format, or urls with a quote in them. They are counted, never guessed |
| `STOPPED EARLY` | `--scan-mib` (16384) ran out. What was not read is not "did not happen" |
| `these lines name 2 nodes` | logs of two nodes in one run. Replay each on its own |
| `in the log's guard column, and no rule of this file` | rules the node had and the candidate does not - or renamed |
| a rule's `… reached only if the allow above did not apply` | an `allow` above it is undecided, so some of these requests may have been exempt |

`./bin/frontcache guard-replay --help` and `guard-suggest --help` list every option.
