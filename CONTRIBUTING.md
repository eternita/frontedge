# Contributing to FrontEdge

Bug reports, documentation fixes and code are all welcome. This page covers how to report a problem, build the
project and get a change merged.

Everyone taking part is expected to follow the [code of conduct](CODE_OF_CONDUCT.md).

## Reporting a bug

Open an [issue](https://github.com/eternita/frontedge/issues) with:

- the FrontEdge version, and how it runs: filter, standalone server or container;
- what you did, what you expected and what happened;
- the relevant config lines (`frontcache.properties`, `guard-rules.conf`, `bots.conf`) and log lines.

**Remove API keys, cookies and visitors' IP addresses first.** Issues are public.

### Security problems

Do not put the details of a vulnerability in a public issue or pull request. Send them through the contact form at
[www.eternita.co](https://www.eternita.co/#contact) instead. What FrontEdge does and does not protect is described
in [docs/security.md](docs/security.md).

## Before you write code

Small fixes can go straight to a pull request. For a new feature, a new dependency, or a change to behavior, config
keys or the plugin API, open an issue first so that we can agree on the approach.

Some changes belong elsewhere:

- **Plugins**, including the plugin template: [eternita/edge-plugins](https://github.com/eternita/edge-plugins).
  If a plugin can do what you need, that is usually the easier route.
- **Runnable examples**: [eternita/edge-examples](https://github.com/eternita/edge-examples).

## Building and testing

You need a JDK 25. With `node` on the `PATH`, the build also runs the console's JavaScript tests; without it, they
are skipped.

```sh
./gradlew build                                               # compile, unit tests, license checks
./gradlew :frontcache-core:test --tests org.frontcache.DocsForAgentsTest   # one test class
./gradlew :frontedge-console:appRun                           # the console on http://localhost:7080
./gradlew dist                                                # the distribution bundles, verified
./tests.sh                                                    # the end-to-end suite
```

`./tests.sh` uses ports 8080, 9080 and 7090. **It kills whatever is listening on them when it finishes, and stops
every running Gradle daemon**, so close anything you need first.

## Making a change

- **Read the relevant part of [CLAUDE.md](CLAUDE.md).** It is written for coding agents, but it is also the most
  complete description of the architecture. It lists the invariants that break without any error, and the tests that
  hold them.
- **Add tests.** A bug fix comes with a test that fails without it. Behavior that only shows on a running node
  belongs in the end-to-end suite, `frontedge-tests`.
- **License headers:** the build fails on a source file without the Apache-2.0 header. `./gradlew licenseFormat` adds it.
- **Dependencies:** the build refuses a bundled library whose license is not in
  `gradle/license/allowed-licenses.json`. Do not extend that list to make a build pass; raise it in an issue.
- **Documentation:** update the page in `docs/` that describes what you changed. A new page also goes into
  [docs/doc-index.md](docs/doc-index.md) and [llms.txt](llms.txt); a test checks the latter.
- **Release note:** if users will notice the change, add it to `docs/release-notes/<version>.md`, where `<version>` is
  the one in [version.properties](version.properties). Put it in the section it fits, and say what an operator has to do.
- **Do not change `version.properties`.** Versions change only as part of a release.

## Pull requests

1. Fork the repository and branch from `main`.
2. Keep each pull request to one change, and explain why it is needed as well as what it does.
3. Start commit messages with the kind of change, as the history does: `feat:`, `fix:`, `docs:`, `refactor:`, `conf:`.
4. Run `./gradlew build`, and `./tests.sh` if you changed how a node or the console behaves.

CI runs the build, the bundles and the end-to-end suite on every pull request, and all of them need to pass.

If you used an AI tool, that is fine. You are still responsible for the change: read it, understand it and test it
before you submit it.

## License of contributions

FrontEdge is licensed under the [Apache License 2.0](LICENSE), and contributions are accepted under the same license.
Submit only work that you have the right to contribute, and point out any third-party code in it so that it can be
listed in [NOTICE](NOTICE).
