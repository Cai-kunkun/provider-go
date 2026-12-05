# Contributing

## Before you open a pull request

```bash
./gradlew clean build     # must pass, including all tests
```

## Rules that matter here

1. **Never commit secrets.** API keys live in the OS credential store, never in
   SQLite, source files, tests, or logs. If you add a code path that touches a
   secret, also add a test that proves it is redacted.
2. **No hardcoded provider URLs.** The gateway is provider-agnostic; a provider
   base URL must always come from user configuration.
3. **Retry safety is not optional.** Anything that could resend a request after
   response bytes have reached the client will be rejected.
4. **Streaming must stay streaming.** If you touch the proxy path, keep
   `ProxyResponder` flushing per chunk and keep the timing assertion passing.
5. **Translations are type-checked.** Adding a string means updating
   `Strings` plus all three implementations (English, 繁體中文, 简体中文).
   The compiler enforces this.

## Database changes

Edit `.sq` files, add a numbered `migrations/<N>.sqm`, regenerate the snapshot
with `:database:generateMainProviderGoDatabaseSchema`, and commit both. The build
fails on drift.

## Reporting platform results

If you build or run on Windows or macOS, please say so in the PR description
with the exact JDK version — the repo currently only claims verified support for
Linux.
