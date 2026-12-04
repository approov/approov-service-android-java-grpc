# Changelog

All notable changes to this package will be documented in this file.

The format is based on Keep a Changelog and this project adheres to Semantic Versioning.

## [3.7.0] - 2026-12-04

Entries marked **Breaking** need a source change. This entry lists the changes since 3.5.4. See [Upgrading from 3.5.x](README.md#upgrading-from-35x).

### Added
- `ApproovServiceMutator.CLOSE_FAILURE` and `ApproovServiceMutator.ALWAYS_PROCEED`. `CLOSE_FAILURE` is the default (`ApproovServiceMutator.DEFAULT`) and keeps the 3.5.x decisions. `ALWAYS_PROCEED` never aborts a call. See [what happens by default](ADVANCED.md#what-happens-by-default).
- `setUseInstallAndAccountMessageSigning()` on the message signing factory, which adds the account signature next to the install signature.
- `ApproovDefaultMessageSigning.combined()` and `combined(ApproovServiceMutator decisions)` give a signer that adds both signatures and makes the decisions you pass, for example `combined(ApproovServiceMutator.ALWAYS_PROCEED)`.
- `getServerAdjustedCurrentTimeMS()`, the current time adjusted to the Approov servers' clock. Message signatures take their `created` and `expires` times from it.
- `setLoggingLevel(ApproovLogLevel)`, `INFO` by default. See [diagnostics](ADVANCED.md#diagnostics).
- `ApproovFetchStatusException`, which carries the token fetch status in `getTokenFetchStatus()`.
- The names shared by all Approov packages: `isApproovServiceEnabled()`, `isApproovProtectionEnabled()`, `setTokenHeader(header, prefix)`, `getTokenHeader()`, `getTokenPrefix()`, `setTraceIDHeader(header)`, `getTraceIDHeader()` and `setInstallAttributes(attrs)`.
- `getUseApproovStatusIfNoToken()` is public.
- `ApproovChannelBuilder` passes more channel settings to the underlying `OkHttpChannelBuilder`, such as `keepAliveTime`, `maxInboundMessageSize`, `enableRetry` and `defaultServiceConfig`. 3.5.4 ignored them or threw. See [ApproovChannelBuilder](REFERENCE.md#approovchannelbuilder).

### Changed
- **Breaking:** The message signing helper classes moved from `io.approov.util.sig` and `io.approov.util.http.sfv` to `io.approov.util.grpc.sig` and `io.approov.util.grpc.http.sfv`. Change the imports in your code that uses them, for example a custom signature parameters factory.
- **Breaking:** `initialize` throws `IllegalArgumentException` for a `null` context or a `null` config. It passes on the SDK's `IllegalArgumentException` for a config that is not valid, and `IllegalStateException` for a config that is different from the one in use. 3.5.4 logged these and returned. Put `initialize` in a `try`/`catch` block.
- **Breaking:** A call without TLS gets no Approov protection. The SDK gets an `http://` URL for it and gives `BAD_URL` for your API domains. Under `CLOSE_FAILURE` the call fails with status `UNAVAILABLE`. Under `ALWAYS_PROCEED` it goes out with no token, trace header, secure string or signature. Use a TLS channel for your API domains.
- The package depends on Approov SDK 3.7.0, where 3.5.4 depended on 3.5.3.
- The install signature is converted from DER with Google Tink 1.23.0, in place of the package's own parser. Tink is bundled in the AAR and relocated, so the published POM adds no dependency.
- A call made before `initialize` goes out without Approov processing, as in bypass mode. 3.5.4 failed the call with `ApproovException("Approov not initialized")`.
- A call whose token fetch returns `BAD_URL` over TLS goes out with no Approov change, as a call without TLS does, if the service mutator lets it proceed. A warning names each secure string header whose placeholder stays.
- Each attempt of a call, a retry included, is decided by the service mutator that was installed when the call started.
- `ApproovChannelBuilder.usePlaintext()` throws `UnsupportedOperationException`, as a channel without TLS gets no Approov protection.
- Each call that the package fails is closed with status `UNAVAILABLE` and the `ApproovException` as its cause, and is not sent. 3.5.4 used `UNAVAILABLE` only for a network failure, and `UNKNOWN` for all other failures.
- A `RuntimeException` from a service mutator hook fails the call with an `ApproovException` that has the original as its cause. In 3.5.4 the call failed with status `UNKNOWN` and the `RuntimeException` as its cause.
- A failed token fetch only affects calls to your Approov API domains, the hosts in your pin set. Calls to other hosts are sent untouched.
- On `NO_APPROOV_SERVICE`, a call to an Approov API domain carries the token header with an empty token, or the status with `setUseApproovStatusIfNoToken(true)`. In 3.5.4 the call had no token header.
- A failed secure string fetch no longer fails the call. The status name replaces the placeholder after any prefix, such as `api-key: REJECTED`, so a backend that checks the value must expect it. A value that is not a secure string key (`UNKNOWN_KEY`) is left as your app wrote it.
- A token fetch failure other than a network failure throws `ApproovFetchStatusException`, a subclass of `ApproovException`.
- Connection validation checks the pins against the certificate chain that the device trust store accepted. It matches the host without regard to case and ignores one trailing dot. If the pins cannot be read, the connection fails. It logs one warning for each Approov host with no pins and no Managed Trust Roots.
- The loggable token of each call is logged at `DEBUG` only. 3.5.4 logged it at `INFO`.
- `getLastARC()` returns the ARC of the last fetch and makes no fetch of its own.

### Deprecated
- `setApproovHeader` and `setApproovTraceIDHeader`. Use `setTokenHeader(header, prefix)` and `setTraceIDHeader(header)`.
- `ApproovNetworkException`. Catch `ApproovFetchStatusException` and check `getTokenFetchStatus()`. It is still thrown.
- `ApproovChannelBuilder(String, ChannelCredentials)` and `ApproovChannelBuilder.forTarget(String, ChannelCredentials)`. They throw `UnsupportedOperationException`, as channel credentials replace the TLS setup that checks the Approov pins. 3.5.4 threw `IllegalStateException`.
- `getMessageSignature`. Use `getAccountMessageSignature`. The first call in the process logs a deprecation warning.

### Removed
- **Breaking:** `setProceedOnNetworkFail(boolean)`. It had no effect in 3.5.4. Install `ApproovServiceMutator.ALWAYS_PROCEED` or turn on `setUseApproovStatusIfNoToken(true)`.
- **Breaking:** `prefetch()`. It had no effect in 3.5.4. The SDK does the prefetch itself.

### Fixed
- Each call's token is bound to the value of its own binding header.
- The Approov processing sees the metadata that your app's own call credentials add, after the metadata of the call, in the order gRPC sends them. A binding header, a secure string placeholder or an `Authorization` header from your call credentials is now bound, substituted or signed. 3.5.4 processed only the metadata of the call.
- A secure string value that the gRPC transport cannot carry, with a character that is not printable ASCII (a tab included), is not substituted. The placeholder stays and a warning names the header. 3.5.4 substituted it, so the transport dropped the header and logged the value's bytes, or sent `?` in place of a character above 0x7F.
- Message signing signs a header that is present with an empty value as an empty value, and covers each component only once (RFC 9421 section 2). For example, a token header named `Authorization` is covered once.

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
