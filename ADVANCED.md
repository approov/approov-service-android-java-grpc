# Advanced Options

The `approov-service-android-java-grpc` package works through two classes. `ApproovChannelBuilder` builds a channel that checks the TLS connection to your API domains. `ApproovClientInterceptor` adds an Approov token to the metadata of each call to your API domains. The token is a signed JWT that provides proof of attestation, which your backend can check.

A standard integration needs nothing from this document. You add the dependency, initialize, and make your calls, as the [README](README.md) shows. The options below change the defaults, for apps with specific needs. You can find every method used in this document in [REFERENCE.md](REFERENCE.md).

| What you need | Read |
| :--- | :--- |
| Understand what reaches your backend | [What each call carries](#what-each-call-carries), then [What happens by default](#what-happens-by-default) |
| Change how network failures are handled | [What happens by default](#what-happens-by-default), then [Service mutators](#service-mutators) |
| Protect calls with signatures | [Message signing](#message-signing), then [Account Message Signing](https://docs.approov.io/operations/message-signing/account/) |
| Replace an embedded API secret | [Secure strings](#secure-strings) |
| Configure startup or runtime activation | [Initialize, then configure](#initialize-then-configure), then [Bypass initialization](#bypass-initialization) |
| Investigate an unexpected result | [Diagnostics](#diagnostics), then [What happens by default](#what-happens-by-default) |

## What each call carries

What the package adds to a call depends on two things:

* the kind of host: a token-protected API domain, a secrets-only API domain, or a host not protected by Approov (one you have not added)
* the outcome of the attestation attempt for the call

Based on the attestation outcome and the kind of host, the package and its [service mutator](#service-mutators) decide what to add to the call. They also decide whether the call goes ahead at all.

| Call goes to | Outcome | What the package adds |
| :--- | :--- | :--- |
| a token-protected domain: an API domain you added to Approov | `SUCCESS` | the token header, and the trace header when the SDK gives a trace ID. Your secure strings, or the [status of each one that could not be fetched](#secure-strings). The signatures, once you install [message signing](#message-signing). |
| a secrets-only domain: an API domain you added with `approov api -add <domain> -noApproovToken` | `UNPROTECTED_URL` | your secure strings, or the status of each one that could not be fetched. No token or trace header, and no signatures. |
| a host not protected by Approov | `UNKNOWN_URL` | nothing |
| a token-fetch failure, to a host protected by Approov | a failure status | depends on the service mutator (see below) |
| a token-fetch failure, to a host not protected by Approov | a failure status | nothing (see below) |
| a call without TLS, or a call whose URL the SDK cannot use, to a host protected by Approov | `BAD_URL` | nothing. Under `CLOSE_FAILURE` the call fails. A warning names each secure string header whose placeholder stays |

A failure status means the app could not complete the attestation. For example, there was no network, or the Approov service could not be reached. The [service mutator](#what-happens-by-default) then decides whether the call fails in the app or is sent. A call that is sent carries the `Approov-Token` header with an empty token after any prefix. If you turned on [setUseApproovStatusIfNoToken](REFERENCE.md#setuseapproovstatusifnotoken), it carries the status name instead. It carries the trace header when the SDK gives a trace ID. It carries no secure strings.

A host protected by Approov is a host in the SDK pin set, that is an API domain you added to Approov. For a host not protected by Approov, the call goes out unchanged, whatever the outcome. The standard mutators never fail it in the app. Only your own mutator can, by throwing from `handleInterceptorFetchTokenResult` (see [Service mutators](#service-mutators)).

The headers your backend may receive:

* `approov-token` carries the Approov token, or is empty (or holds the [status](REFERENCE.md#setuseapproovstatusifnotoken)) when no token could be fetched. Only your backend can tell from the token whether the app passed. See [Approov tokens](https://docs.approov.io/core-concepts/approov-tokens/architecture-and-security/).
* `signature` and `signature-input` carry the signatures, once you install [message signing](#message-signing).
* `approov-traceid` is an optional debug header. Your backend passes it through unchanged.

gRPC sends metadata names in lowercase, so your backend receives `Approov-Token` as `approov-token`.

The package adds the token and the signatures to each attempt of a call when gRPC opens its stream, so a retry gets a new token. The [service mutator](#service-mutators) that was installed when the call started decides for every attempt. A streaming call keeps the token and the signatures of its stream for as long as the stream is open. If your backend checks the token expiry or the signature `expires` time on later messages of a stream, open a new stream before they expire.

## What happens by default

For every call it processes, the `ApproovClientInterceptor` fetches an Approov token for the host of the channel. It does not process a call made before `initialize`, a call in [bypass mode](#bypass-initialization) or a call to an [excluded URL](#excluding-urls). It then applies the decisions of the installed [service mutator](#service-mutators). The package provides three standard ones:

* `ApproovServiceMutator.CLOSE_FAILURE` keeps the 3.5.x token decisions for your API domains. A failed token fetch fails the call in the app.
* `ApproovServiceMutator.ALWAYS_PROCEED` never fails a call because of its token fetch. Whatever the token fetch outcome, the call is sent, and your backend decides. Your backend is then the enforcement point.
* `ApproovServiceMutator.DEFAULT` is the mutator installed out of the box. `setServiceMutator(null)` puts it back, and so does each `initialize` that succeeds. `DEFAULT` points to whatever the release considers default behaviour, which is currently `CLOSE_FAILURE`.

To opt in to always proceeding:

```java
ApproovService.setServiceMutator(ApproovServiceMutator.ALWAYS_PROCEED);
```

In the table below, "an Approov protected host" means one of the API domains you added to Approov, of either kind.

| Approov token fetch status | `CLOSE_FAILURE` (default) | `ALWAYS_PROCEED` |
| :--- | :--- | :--- |
| `SUCCESS` | proceeds with the token, any trace header, the secure strings and, with message signing installed, the signatures | same |
| `UNPROTECTED_URL` (secrets-only API) | proceeds with the secure strings only, no Approov headers | same |
| `UNKNOWN_URL` (host not protected by Approov) | proceeds untouched | same |
| `NO_APPROOV_SERVICE`, Approov protected host | proceeds with an empty token header (or the status) and any trace header, but no secure strings | same |
| `NO_NETWORK`, `POOR_NETWORK`, `MITM_DETECTED`, Approov protected host | fails with `ApproovNetworkException`, which can be retried. This is a deprecated subclass of `ApproovFetchStatusException`, so catch `ApproovFetchStatusException` and read `getTokenFetchStatus()`. With `setUseApproovStatusIfNoToken(true)` it proceeds with the status in the token header instead | proceeds with an empty token header (or the status) and any trace header, but no secure strings |
| any other status (`INTERNAL_ERROR`, `BAD_URL`, ...), Approov protected host | fails with `ApproovFetchStatusException` | proceeds with an empty token header (or the status) and any trace header, but no secure strings |
| any failure status, host not protected by Approov | proceeds untouched, and no standard mutator fails it | same |

"The status" in this table means the status name in the token header, after any prefix, when you turn on [setUseApproovStatusIfNoToken](REFERENCE.md#setuseapproovstatusifnotoken). A call that goes ahead after a failed token fetch is signed too, if you installed [message signing](#message-signing).

When the package fails a call, the interceptor does not send it and closes it with status `UNAVAILABLE`, with the `ApproovException` as the cause.

These are the token fetch decisions only. Under either mutator, these still fail the call:

* a TLS connection that fails the check
* an abort that your own hooks ask for

## Message signing

The signer, `ApproovDefaultMessageSigning`, adds RFC 9421 message signatures to every call that carries the Approov token header.

Message signing is **off unless you install it**. If you do not need signatures, keep the default and install nothing.

The signer is implemented as a service mutator, so installing another mutator, passing `null` to `setServiceMutator` or a successful `initialize` removes it. The signer makes the standard decisions, the same as `CLOSE_FAILURE`. If those suit you, give it a default factory and install it right after `initialize`, as in the example. To sign under other decisions, such as `ALWAYS_PROCEED`, use [`combined`](#sign-with-other-decisions).

```java
ApproovService.setServiceMutator(new ApproovDefaultMessageSigning().setDefaultFactory(
        ApproovDefaultMessageSigning.generateDefaultSignatureParametersFactory()));
```

Once the signer is installed, every call that carries the Approov token header is signed with the install signature, `ecdsa-p256-sha256`. It uses a key unique to the app installation, held in the Android Keystore. Its dictionary member is `install`.

You can add the account signature, `hmac-sha256`, with `setUseInstallAndAccountMessageSigning()` on the factory. Use `setUseAccountMessageSigning()` for the account signature only. It uses an account signing key that is specific to your account and to the device. The app receives it when it passes attestation. Its member is `account`. Both are members of the same `Signature` and `Signature-Input` headers, over the same covered components. If one signature cannot be produced, the call goes ahead with the other, or unsigned.

The default factory covers the method (`POST` for every gRPC call), the target URI, the token and trace headers, and `Authorization` when present. It adds `created` and a 15 second `expires`, from [getServerAdjustedCurrentTimeMS](REFERENCE.md#getserveradjustedcurrenttimems). The signed target URI is `https://<host>[:<port>]/<package>.<Service>/<Method>`. It leaves out the port when the port is 443.

A call to a secrets-only API that the SDK reports as `UNPROTECTED_URL` carries no token header and is not signed. A call to an Approov protected host can go ahead after a failed token fetch. It then still carries the token header, empty or with the status. So the signer signs it too, over that value.

Each `initialize` that succeeds puts back the `DEFAULT` mutator, which removes the signer. So install it again after each `initialize`.

To sign under decisions that `combined` does not offer, combine them with the signer in a mutator of your own. Your mutator makes its decisions and calls the signer from its `handleInterceptorProcessedRequest`. This mutator makes the `ALWAYS_PROCEED` token decisions and signs:

```java
class ProceedAndSign implements ApproovServiceMutator {
    private final ApproovDefaultMessageSigning signer = new ApproovDefaultMessageSigning().setDefaultFactory(
            ApproovDefaultMessageSigning.generateDefaultSignatureParametersFactory());

    @Override
    public boolean handleInterceptorFetchTokenResult(Approov.TokenFetchResult result, String url)
            throws ApproovException {
        return ApproovServiceMutator.ALWAYS_PROCEED.handleInterceptorFetchTokenResult(result, url);
    }

    @Override
    public ApproovRequest handleInterceptorProcessedRequest(ApproovRequest request, ApproovRequestMutations changes)
            throws ApproovException {
        return signer.handleInterceptorProcessedRequest(request, changes);
    }
}

ApproovService.setServiceMutator(new ProceedAndSign());
```

To change the metadata before it is signed, make your change first and then call the signer. Let an exception from the signer propagate unchanged.

Your backend receives `Signature` and `Signature-Input` headers whose members include `install`, `account` or both. The package logs under the `ApproovMsgSign` tag. It logs a missing install or account signature as a warning once per process. It logs a call sent unsigned as an error once per process. It logs later occurrences at debug level. Only an unsupported signature algorithm fails the call.

Your backend verifies the signatures as [Installation Message Signing](https://docs.approov.io/operations/message-signing/installation/) and [Account Message Signing](https://docs.approov.io/operations/message-signing/account/) describe.

Message signing on gRPC has these limits:

* There is no body digest. The interceptor cannot see the gRPC message body, so the signature does not cover it.
* gRPC does not follow redirects, so a call is signed once, for the host of its channel.
* The package changes only the metadata of a call.

### Sign with other decisions

`ApproovDefaultMessageSigning.combined(decisions)` returns a signer that adds both the install and the account signature. It makes the decisions of `decisions`: `ApproovServiceMutator.CLOSE_FAILURE`, `ALWAYS_PROCEED`, `DEFAULT` or a mutator of your own. `combined()` uses `ApproovServiceMutator.DEFAULT`, the same as `CLOSE_FAILURE`. If `decisions` is `null`, the call throws `IllegalArgumentException`. A signature that cannot be produced is left out, and the call goes ahead with the other signature or unsigned. Your backend can check the install signature only if the Approov token carries the install public key. Turn that on for your account with `approov policy -setInstallPubKey on` (see [installation message signing](https://docs.approov.io/operations/message-signing/installation/)). Each call returns a new `ApproovDefaultMessageSigning`, so `setDefaultFactory` and `putHostFactory` on it change only that signer.

```java
ApproovService.setServiceMutator(
        ApproovDefaultMessageSigning.combined(ApproovServiceMutator.CLOSE_FAILURE));

ApproovService.setServiceMutator(
        ApproovDefaultMessageSigning.combined(ApproovServiceMutator.ALWAYS_PROCEED));
```

## Header names

You can change the name of the token header and the trace header, and the prefix in front of the token. By default, the token goes in `Approov-Token` with no prefix, and the trace ID in `Approov-TraceID`.

Change them when your backend expects the token in another header, such as `Authorization` with a `Bearer ` prefix, or does not want the trace header. Passing `null` turns the trace header off.

```java
ApproovService.setTokenHeader("Authorization", "Bearer ");   // default "Approov-Token", no prefix
ApproovService.setTraceIDHeader(null);                       // default "Approov-TraceID"; null disables
```

The trace header is sent only when the SDK gives a trace ID that is not empty.

Each `initialize` that succeeds puts these back to their defaults, so set them after it.

## Bypass initialization

Initialize with an empty string instead of the account ID to start the package in bypass mode. In bypass mode the package is enabled but protects nothing: `isApproovServiceEnabled()` is `true` and `isApproovProtectionEnabled()` is `false`. In this mode:

* calls through the `ApproovClientInterceptor` go out unchanged. There is no token, signing or secure strings.
* channels from `ApproovChannelBuilder` use OS trust only.
* the methods that call the SDK throw `ApproovException` without calling it.

Before any `initialize`, calls through the interceptor also go out unchanged, as in bypass mode. Call `initialize` in `Application.onCreate`, before the app makes its first call.

Bypass mode is a starting or fallback state. Use it, for example, while your app fetches the account ID remotely. The README example also uses it as a guard, in case the account ID does not reach the app intact.

```java
ApproovService.initialize(context, "");
```

A later `initialize` with the account ID turns Approov on at runtime, if the SDK accepts it. Like each `initialize` that succeeds, it resets the configuration to its defaults, so make your configuration calls again after it.

Once protection is on, the package ignores an `initialize` with an empty string, and resets nothing. The SDK rejects a later `initialize` with a different account ID. Its exception reaches your code, and the package state is unchanged. See [initialize in the reference](REFERENCE.md#initialize).

In bypass mode, the `ApproovService` tag logs `initialize: bypass mode, Approov protection not active` at `INFO`.

## Initialize, then configure

You normally initialize the package once. Call `initialize` and handle any exception it throws. It is synchronous and does not need network access. Then make every configuration call your app needs, such as:

* the token, trace and binding headers, and `setUseApproovStatusIfNoToken`
* substitution headers
* exclusion regular expressions
* the service mutator, and so message signing
* the logging level

Until your configuration calls run, calls use the defaults.

```java
ApproovService.initialize(getApplicationContext(), "<your-approov-account-id>");
ApproovService.setServiceMutator(ApproovServiceMutator.ALWAYS_PROCEED);
```

Each `initialize` that succeeds resets these settings to their defaults:

* the token, trace and binding headers
* `setUseApproovStatusIfNoToken`
* the substitution headers and the exclusions
* the service mutator

It also clears `getLastARC()`. It keeps the logging level. Any other setting made before `initialize` is lost. `addSubstitutionHeader` before the first `initialize` is ignored and logged as an error.

Two kinds of `initialize` change nothing. The first has an empty account ID after protection is on, and the package ignores it. The second is one that the SDK rejects, for example a repeat call with a different account ID. The SDK exception then reaches your code.

When the SDK initializes, `initialize` logs `initialize: Approov protection enabled` at `INFO`.

## Token binding

[Token binding](https://docs.approov.io/backend-integration/token-binding/) ties the Approov token to the value of a header on the call, typically an OAuth `Authorization` header. A token then cannot be replayed with different credentials.

There is no binding header by default. Set one when your calls carry a credential header whose value changes rarely, such as a long-lived OAuth token. Each new value makes the package fetch a new token from the Approov service.

```java
ApproovService.setBindingHeader("authorization");
```

Each call's token is bound to that call's own header value. The header can be in the call metadata or come from your app's call credentials. If both have a value, the value from the call credentials is used, as it is the last value gRPC sends. The SDK holds one binding value for the whole app. So for every call that carries the binding header, the package sets the value and fetches the token as one step. Do not call `setDataHashInToken` or `fetchToken` while calls that carry the binding header are in flight, as that can bind a token to the wrong value. Do not use one header for both token binding and secure strings.

## Secure strings

[Secure strings](https://docs.approov.io/backend-integration/secure-strings/) let you remove API keys and other secrets from your app. An app that passes attestation receives them at runtime from the Approov service. You put a placeholder in a metadata header, and the package replaces it with the secret before the call is sent.

By default there are no substitution headers, so a secure string placeholder goes out unchanged. Register the headers whose values are secure string keys.

```java
ApproovService.addSubstitutionHeader("api-key", null);           // whole value is the key
ApproovService.addSubstitutionHeader("authorization", "Bearer "); // value after the prefix is the key
```

A secure string is substituted only on a call whose token fetch returned `SUCCESS` or `UNPROTECTED_URL`. On any other call the placeholder stays. If a value's secure string fetch fails, the value after any prefix is replaced by the fetch status name and the call goes ahead. `UNKNOWN_KEY` is the exception: no secure string is defined for that value, so it is left as your app wrote it.

The gRPC transport carries a metadata value only if every character is printable ASCII (0x20 to 0x7E). It drops a value with a tab or another control character, and it changes a character above 0x7F to `?`. So a secure string value with such a character is not substituted: the placeholder stays, the call goes ahead, and the package logs a warning that names the header, never the value. Define secure strings that you send in headers with printable ASCII only.

Your backend receives the secret in place of the key. When it does not, two things give the reason: the value it receives, and the `Secure string not substituted` log line at `DEBUG`. The value is a status name such as `REJECTED`, or the key itself.

## Excluding URLs

A call whose URL contains a match for an exclusion regular expression is sent untouched, without a token fetch. The URL of a gRPC call is `https://<host>/<package>.<Service>/<Method>`. The expression is not anchored. Use `^` and `$` to match the whole URL. The default `handleInterceptorShouldProcessRequest` applies the exclusions, so a mutator that overrides it without calling the default drops them.

There are no exclusions by default. Use them for calls to your API domains that should not fetch a token, such as a health check.

```java
ApproovService.addExclusionURLRegex("^https://grpc\\.example\\.com/grpc\\.health\\..*");
```

Connection checks still apply to excluded calls on domains added to Approov. Each `initialize` that succeeds resets the exclusions.

`addExclusionURLRegex` logs the expression at `DEBUG`. An invalid regular expression is logged as an error and nothing is added.

## Connection validation

A channel from `ApproovChannelBuilder` checks the TLS connection to each domain you added to Approov. It checks the certificate chain that the device trust store accepted against the certificate public keys configured for the domain. For a domain with none defined, it falls back to the [Managed Trust Roots](https://docs.approov.io/security-configuration/dynamic-pinning/#managed-trust-roots).

It is on by default for every domain you added to Approov. A connection that fails the check fails its TLS handshake, so the calls on it fail.

* The host is matched without regard to case, and one trailing dot is ignored.
* A domain you added with no pins and no Managed Trust Roots is not checked. The package logs one warning for each such host.
* If the pins cannot be read, the connection fails.
* The package does not call `handlePinningShouldProcessRequest` of the service mutator. It always checks the pins of a domain you added to Approov.

A pin change applies to new connections. A gRPC channel keeps its connection open, so rebuild a long-lived channel if a pin change must apply at once.

## Service mutators

A service mutator, an `ApproovServiceMutator`, is the object that holds the package's decisions, such as whether a failed token fetch fails the call. It has one method for each decision, and the package asks the installed mutator at each decision point. The standard mutators and their decisions are in [What happens by default](#what-happens-by-default).

Write your own mutator when your app needs a decision that the standard ones do not make. Every method has a default, so override only what you need. A mutator of your own that should never abort a call delegates the token decisions to `ApproovServiceMutator.ALWAYS_PROCEED`. A mutator you install applies only to calls processed after the call to `setServiceMutator`.

The package's signer is also a mutator. To combine it with decisions of your own, see [Message signing](#message-signing).

The hooks:

| Hook | Decides |
| :--- | :--- |
| `handleInterceptorShouldProcessRequest` | whether a call receives Approov processing at all (by default, every call that is not excluded) |
| `handleInterceptorFetchTokenResult` | given the token fetch result, whether to send the call with its Approov headers, send it without them, or abort it |
| `handleInterceptorHeaderSubstitutionResult` | whether to apply a secure string substitution |
| `handleInterceptorProcessedRequest` | final changes to the metadata of the processed call. The signer signs here, so a mutator that calls it makes its own changes first |
| `handlePinningShouldProcessRequest` | nothing in this package, which does not call it |
| `handlePrecheckResult`, `handleFetchTokenResult`, `handleFetchSecureStringResult`, `handleFetchCustomJWTResult` | how the direct methods turn a result into an exception |

## Diagnostics

The package writes a diagnostic line for each token fetch, and for each secure string it does not deliver.

These lines are written at debug level, which is off by default (see [setLoggingLevel](REFERENCE.md#setlogginglevel)).

To write them, set the level in a debug build:

```java
ApproovService.setLoggingLevel(ApproovLogLevel.DEBUG);
```

Or enable debug logging for the `ApproovService` tag, with no rebuild. This works on any installed build, including a release one. It raises any level except `OFF` to `DEBUG`. It lasts until you set it back or the device reboots:

```sh
adb shell setprop log.tag.ApproovService DEBUG
```

The package never logs a token. For each call it processes, it logs the [loggable form](https://docs.approov.io/core-concepts/approov-tokens/architecture-and-security/#loggable-tokens) of the result. Its `arc` claim, the [Attestation Response Code](https://docs.approov.io/app-integration/frontend/attestation/#attestation-response-code), tells why attestation gave that result. The direct methods, such as `fetchToken`, log only the status. For example:

```
D/ApproovService: Token for grpc.example.com: {"did":"...","exp":1757400000,"arc":"IXPSB7TRK26LXE3M", ...,"sip":"a1b2c3"}
```

To find the reasons behind an `arc`, see [decoding an Attestation Response Code](https://docs.approov.io/app-integration/frontend/attestation/#decoding-an-attestation-response-code). Your account's [metrics](https://docs.approov.io/operations/metrics-graphs/grafana-overview/) show the same results in aggregate. A [development signing certificate](https://docs.approov.io/operations/app-signing-certificates/development-and-testing/#development-app-signing-certificates) lets debug builds and emulators pass attestation.
