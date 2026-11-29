# Changelog

All notable changes to this package will be documented in this file.

The format is based on Keep a Changelog and this project adheres to Semantic Versioning.

## [3.7.0] - 2026-11-29

Entries marked **Breaking** need a source change. See [Upgrading from 3.5.x](README.md#upgrading-from-35x).

### Added
- `ApproovServiceMutator`, installed with `setServiceMutator`, holds the decisions of the package. `ApproovServiceMutator.CLOSE_FAILURE`, the default, keeps the 3.5.3 decisions, and `ALWAYS_PROCEED` never aborts a call. See [what happens by default](ADVANCED.md#what-happens-by-default).
- Message signing (RFC 9421) with `ApproovDefaultMessageSigning`. It is off until you install it, and adds the install signature by default. `setUseInstallAndAccountMessageSigning()` adds the account signature too, and `setUseAccountMessageSigning()` gives the account signature only. See [message signing](ADVANCED.md#message-signing).
- `ApproovDefaultMessageSigning.combined()` and `combined(ApproovServiceMutator decisions)` give a signer that adds both signatures and makes the decisions you pass, for example `combined(ApproovServiceMutator.ALWAYS_PROCEED)`.
- The message signing helper classes are in `io.approov.util.grpc.sig` and `io.approov.util.grpc.http.sfv`. Google Tink 1.23.0 is bundled in the AAR and relocated, so the published POM adds no dependency.
- `getAccountMessageSignature` and `getInstallMessageSignature`.
- `getServerAdjustedCurrentTimeMS()`, the current time adjusted to the Approov servers' clock. Message signatures take their `created` and `expires` times from it.
- The `Approov-TraceID` header, sent when the SDK gives a trace ID. Use `setTraceIDHeader` to change its name or to disable it.
- `setUseApproovStatusIfNoToken`, which sends the token fetch status in the token header when no token is available.
- `addExclusionURLRegex` and `removeExclusionURLRegex`, which send matching calls untouched. See [excluding URLs](ADVANCED.md#excluding-urls).
- `setLoggingLevel(ApproovLogLevel)`, `INFO` by default. See [diagnostics](ADVANCED.md#diagnostics).
- `initialize(context, config, comment)`, which passes the comment to the SDK unchanged.
- `ApproovFetchStatusException`, which carries the token fetch status in `getTokenFetchStatus()`.
- The names shared by all Approov packages: `isApproovServiceEnabled()`, `isApproovProtectionEnabled()`, `setTokenHeader(header, prefix)`, `getTokenHeader()`, `getTokenPrefix()`, `setTraceIDHeader(header)`, `getTraceIDHeader()` and `setInstallAttributes(attrs)`.

### Changed
- **Breaking:** `initialize` throws `IllegalArgumentException` for a `null` context or a `null` config. It passes on the SDK's `IllegalArgumentException` for a config that is not valid, and `IllegalStateException` for a config that is different from the one in use. 3.5.3 logged these and returned. Put `initialize` in a `try`/`catch` block.
- **Breaking:** A call without TLS gets no Approov protection. The SDK gets an `http://` URL for it and gives `BAD_URL` for your API domains. Under `CLOSE_FAILURE` the call fails with status `UNAVAILABLE`. Under `ALWAYS_PROCEED` it goes out with no token, trace header, secure string or signature. Use a TLS channel for your API domains.
- The package depends on Approov SDK 3.7.0, where 3.5.3 depended on 3.5.3.
- A failed token fetch only affects calls to your Approov API domains, the hosts in your pin set. Calls to other hosts are sent untouched.
- On `NO_APPROOV_SERVICE`, a call to an Approov API domain carries the token header with an empty token, or the status with `setUseApproovStatusIfNoToken(true)`.
- A failed secure string fetch no longer fails the call. The status name replaces the placeholder after any prefix, such as `api-key: REJECTED`, so a backend that checks the value must expect it. A value that is not a secure string key (`UNKNOWN_KEY`) is left as your app wrote it.
- A token fetch failure other than a network failure throws `ApproovFetchStatusException`, a subclass of `ApproovException`.
- Each successful `initialize` resets the configuration to its defaults, so make your configuration calls after it. An empty config after protection is on is ignored.
- In bypass mode (`""`), calls go out unchanged, and the methods that call the SDK throw `ApproovException` with the message `<method>: SDK not initialized`.
- Connection validation checks the pins against the certificate chain that the device trust store accepted. It matches the host without regard to case and ignores one trailing dot. If the pins cannot be read, the connection fails. It logs one warning for each Approov host with no pins and no Managed Trust Roots.
- A pin change applies to new connections. Rebuild a long-lived channel to apply it at once.
- The loggable token of each call is logged at `DEBUG` only.
- `getLastARC()` returns the ARC of the last fetch and makes no fetch of its own.

### Deprecated
- `setApproovHeader` and `setApproovTraceIDHeader`. Use `setTokenHeader(header, prefix)` and `setTraceIDHeader(header)`.
- `getMessageSignature(message)`. Use `getAccountMessageSignature`.
- `ApproovNetworkException`. Catch `ApproovFetchStatusException` and check `getTokenFetchStatus()`. It is still thrown.

### Removed
- **Breaking:** `setProceedOnNetworkFail(boolean)`. In 3.5.3, `setProceedOnNetworkFail(true)` let a call go ahead without a token after a network failure. Install `ApproovServiceMutator.ALWAYS_PROCEED` or turn on `setUseApproovStatusIfNoToken(true)`.
- **Breaking:** `prefetch()`. The SDK does the prefetch itself.

### Fixed
- A `null` prefix in `setTokenHeader` or `setApproovHeader` is no prefix. It no longer adds the text `null` before the token.
- Each call's token is bound to the value of its own binding header.
- A secure string header has one value after substitution.
- A call that the package fails is closed with status `UNAVAILABLE` and the `ApproovException` as its cause, and is not sent. In 3.5.3 the call did not complete.
- A `RuntimeException` from a service mutator hook fails the call with an `ApproovException` that has the original as its cause.

## [3.5.4] - 2026-11-30

Entries marked **Breaking** need a source change.

### Added
- Added a customizable service mutator system (`ApproovServiceMutator`, default `ApproovServiceMutator.DEFAULT`), installable via `setServiceMutator` / `getServiceMutator`, allowing the default fail-closed token-fetch and attestation-result handling to be overridden.
- Added HTTP message signing (RFC 9421) via `ApproovDefaultMessageSigning` (an `ApproovServiceMutator`). It adds `Signature` / `Signature-Input` metadata once an Approov token is present. The default factory signs `@method`, `@target-uri`, the Approov token and trace-ID headers, and the `Authorization` header when present, using install (ES256) signing by default; account (HMAC-SHA256) signing is also supported. No body digest is produced for gRPC (there is no accessible request body at the interceptor layer). The ES256 ASN.1/DER signature is decoded to raw `r||s` form by a self-contained byte parser, adding no new dependency.
- Message signing is **fail-open**: signing failures (no signature available, base64 decode failure, ASN.1/DER decode failure) proceed unsigned and are logged at error level. Only an unsupported signing algorithm fails closed (throws `ApproovException`).
- Added `getInstallMessageSignature` and `getAccountMessageSignature`.
- Added `setApproovTraceIDHeader` (default `Approov-TraceID`) to configure or disable the optional trace ID header, which is sent on protected requests when the SDK gives a trace ID.
- Added `setUseApproovStatusIfNoToken` to inject the fetch status string into the token header when no real token is available.
- Added `addExclusionURLRegex` / `removeExclusionURLRegex` to exclude matching requests from Approov mutation (pinning may still apply).
- The `ApproovClientInterceptor` now threads the RPC path (`"/" + method.getFullMethodName()`) through to the service layer for message signing (`@path` / `@target-uri`) and exclusion URL matching.
- Added `README.md`, `USAGE.md`, and `REFERENCE.md` documentation files for the service layer.
- Added `SECURITY.md` file.

### Changed
- Refactored `ApproovService.addApproov` to route through the active `ApproovServiceMutator` (exclusion check → token fetch → token/trace headers → header substitution → processed-request hook). A new `addApproov(String host, String path, Metadata headers)` overload threads the RPC path; the previous `addApproov(String host, Metadata headers)` is deprecated and delegates to it.
- On every **successful** initialization (including same-config re-initialization and bypass→protected upgrades), the service-layer state — including the custom service mutator — is reset to its defaults (Service Mutator Reset).
- `initialize` forwards every non-empty config to the SDK, and the new `initialize(context, config, comment)` passes the comment to the SDK unchanged. A config that is not valid, or that is different from the config in use, is logged and the call has no effect, as in 3.5.3.
- In bypass mode (empty config), `setDevKey`, `precheck`, `getDeviceID`, `setDataHashInToken`, `fetchToken`, `fetchSecureString`, `fetchCustomJWT` and `setInstallAttrsInToken` throw `ApproovException` with the message `<method>: SDK not initialized`. `getLastARC` returns `""`, and `getAccountMessageSignature` and `getInstallMessageSignature` return `null`.

### Deprecated
- **Breaking:** `setProceedOnNetworkFail` is now a no-op. In 3.5.3, `setProceedOnNetworkFail(true)` let a request continue without a token after a networking failure. Now the gRPC call fails with status `UNAVAILABLE` and an `ApproovNetworkException` cause. To continue, call `setUseApproovStatusIfNoToken(true)`, which sends the fetch status in the token header, or install your own `ApproovServiceMutator` with `setServiceMutator`.
- `prefetch()` is now a no-op. The SDK manages prefetching itself.
- `getMessageSignature` is deprecated in favor of `getAccountMessageSignature` / `getInstallMessageSignature`; it now delegates to `getAccountMessageSignature`.

### Fixed
- `setApproovHeader(header, prefix)` now treats a `null` prefix as no prefix (empty string). Previously a `null` prefix was concatenated directly with the token, producing a malformed `"null<token>"` header value; the behaviour now matches `addSubstitutionHeader`.
- Request processing iterates a synchronized snapshot of the substitution-header map instead of the live map, removing a `ConcurrentModificationException` window when `initialize()` resets state on another thread while a request is in flight.
- A substituted secure string header has one value. The service layer removes earlier values of the same header.
- The published AAR now bakes the release version into `BuildConfig.APPROOV_SERVICE_VERSION` (CI passes `-PapproovServiceVersion=<tag>`); previously the Maven-published artifact reported the local-dev default `"dev"`.

### Security
- TLS pinning behaviour clarified. `ApproovPinningHostnameVerifier` reads the current live Approov pins via `ApproovService.getPins`; the obsolete `ApproovService.prefetch()` call (a no-op) was removed from the verify path. The standard OS hostname/certificate verification still runs first, and bypass mode (empty-config initialization) still applies OS certificate validation. Pins are enforced at TLS handshake time, so a tightened pin set takes effect on the next (re)connection; an already-established long-lived gRPC/HTTP-2 channel is not forcibly torn down — callers needing immediate enforcement on live connections should rebuild the channel after a configuration update.

## [3.5.3] - 2026-01-15

### Added
- Added `getLastARC` method to expose the last Attestation Response Code.
- Exposed application install attributes to the service layer.
- Updated underlying Approov Android SDK to version 3.5.3.

## [3.5.1] - 2025-10-17

### Changed
- Updated underlying Approov Android SDK dependency to version 3.5.1.

## [3.5.0] - 2025-08-01

### Changed
- Updated underlying Approov Android SDK dependency to version 3.5.0.
