# Reference
This page lists every public static method of `ApproovService`, the entry point of the Approov Package for gRPC on Android. It also lists the other public classes of the package. To use them, import:

```java
import io.approov.service.grpc.ApproovService;
import io.approov.service.grpc.ApproovChannelBuilder;
import io.approov.service.grpc.ApproovClientInterceptor;
```

The rest of this introduction explains what happens to calls made through the interceptor, and which exceptions your app can see. The methods follow it.

A call made through an `ApproovClientInterceptor` sometimes cannot be protected, for example because no token could be fetched. Whether it is still sent is decided by the installed [service mutator](ADVANCED.md#service-mutators), an `ApproovServiceMutator`. See [setServiceMutator](#setservicemutator) and [what happens by default](ADVANCED.md#what-happens-by-default).

* The default, `ApproovServiceMutator.DEFAULT`, is `CLOSE_FAILURE`. It makes the same decisions as 3.5.x. A call goes ahead on `SUCCESS`, and on `NO_APPROOV_SERVICE` with an empty token header. Otherwise it fails with one of the `ApproovException` subclasses listed below.
* With `ApproovServiceMutator.ALWAYS_PROCEED` the call always goes ahead. If it could not be protected, it carries the token header with an empty token after any prefix. It carries the trace header whenever the SDK gives one. It carries no secure strings.
* With [setUseApproovStatusIfNoToken](#setuseapproovstatusifnotoken) turned on, such a call carries the fetch status name in the token header instead of an empty token. Under `CLOSE_FAILURE` this also lets `NO_NETWORK`, `POOR_NETWORK` and `MITM_DETECTED` go ahead with the status instead of failing.

Some calls are never failed by a token fetch:

* A token fetch failure for a host that is not one of your Approov API domains goes out unchanged. Your API domains are the keys of the SDK pin set, not counting the `*` key. If the pin set is empty or cannot be read, no host counts. No standard mutator aborts such a call. Only an exception your own mutator throws from `handleInterceptorFetchTokenResult` aborts it.
* A call to an API you added with `-noApproovToken` (status `UNPROTECTED_URL`) receives its secure strings, but no Approov header.
* A call to a host you have not added to Approov (status `UNKNOWN_URL`) is sent unchanged.

When the package fails a call, the interceptor does not send it and closes it with status `UNAVAILABLE`, with the `ApproovException` as the cause. These exceptions can fail a call:

* a token fetch failure, under the decisions of the installed mutator
* an unsupported signing algorithm in the message signing configuration
* an abort that your app asks for through a service mutator
* an exception that the Approov SDK throws while the call is processed. The `ApproovException` has the SDK's exception as its cause, and the message `Wrapped <exception class>: <exception message>`.

A connection that fails the [connection validation](ADVANCED.md#connection-validation) fails its TLS handshake, so the calls on it fail.

The direct methods (`precheck`, `fetchToken`, `fetchSecureString`, `fetchCustomJWT` and so on) return a value to your code. They report a failure with the exceptions described below.

Before `initialize`, and in [bypass mode](ADVANCED.md#bypass-initialization), a call through the interceptor goes out without any Approov processing.

Many methods throw an `ApproovException` when there is a problem. It is an `IOException`, so it is a checked exception, and `getMessage()` gives a description. It has these subclasses:

* `ApproovFetchStatusException`, a subclass of `ApproovException`, carries the SDK fetch status in `getTokenFetchStatus()`.
* `ApproovNetworkException`, a subclass of `ApproovFetchStatusException`, means a network problem caused the failure (`NO_NETWORK`, `POOR_NETWORK` or `MITM_DETECTED`). Your app should let the user retry. This class is deprecated: catch `ApproovFetchStatusException` and check `getTokenFetchStatus()` instead. It is still thrown, so existing handlers keep working.
* `ApproovRejectionException`, a subclass of `ApproovFetchStatusException`, means the app failed attestation. `getARC()` returns the [Attestation Response Code](https://approov.io/docs/latest/approov-usage-documentation/#attestation-response-code). Your user can give it to your app support, who can then find the reason for the failure without it being revealed to the user. `getRejectionReasons()` returns the [Rejection Reasons](https://approov.io/docs/latest/approov-usage-documentation/#rejection-reasons) as a comma separated list, if the feature is enabled.

While [isApproovProtectionEnabled](#isapproovprotectionenabled) is `false`, these methods throw `ApproovException` with the message `<method>: SDK not initialized`, without calling the SDK: `setDevKey`, `precheck`, `getDeviceID`, `getServerAdjustedCurrentTimeMS`, `setDataHashInToken`, `fetchToken`, `fetchSecureString`, `fetchCustomJWT`, `setInstallAttributes` and `setInstallAttrsInToken`.

## initialize
Initializes the Approov SDK, which turns on the Approov features.

The `config` parameter is your Approov account ID. It is in your onboarding email, and the Approov CLI gives it with `approov sdk -getConfigString` (the CLI and the SDK call it the SDK config string). It is not a secret, and it is the same for every app in your account.

The package passes every non-empty account ID to the Approov SDK, with the comment exactly as you passed it, and the SDK decides.

* The first initialization succeeds.
* A call with the same account ID and comment again is reported by the SDK as already initialized, and `initialize` returns. So every part of your app that uses Approov may call it.
* A `null` context throws `IllegalArgumentException` with the message `initialize: null context`. A `null` account ID throws `IllegalArgumentException` with the message `config must not be null; pass "" for bypass mode`.
* For an account ID that is not valid, the SDK's own `IllegalArgumentException` reaches your code unchanged. For an account ID that is different from the one in use, the SDK's own `IllegalStateException` reaches your code unchanged. The package state stays as it was.

Every `initialize` that is not ignored resets the configuration to its defaults. A repeat call with the same account ID resets it too. The reset covers:
* the token header and prefix, and the trace header
* `setUseApproovStatusIfNoToken`
* the binding header
* the service mutator, and so any message signing
* the substitution headers and the exclusions
* the value of `getLastARC()`

The logging level is not reset. An empty account ID while protection is enabled is ignored, and resets nothing. So initialize first, then make your configuration calls. See [initialize, then configure](ADVANCED.md#initialize-then-configure).

```java
void initialize(Context context, String config)
```

Pass the [application context](https://developer.android.com/reference/android/content/Context#getApplicationContext()) as the `context` parameter.

You can pass an empty string instead of the account ID to skip initializing the Approov SDK. This is bypass mode:

* `isApproovServiceEnabled()` returns `true` and `isApproovProtectionEnabled()` returns `false`.
* The SDK is not called.
* Calls through the interceptor go out with no Approov token, message signing or secure strings. Channels from `ApproovChannelBuilder` use OS trust only.

A later `initialize` with the account ID is passed to the SDK, and turns on Approov protection if the SDK accepts it. See [bypass initialization](ADVANCED.md#bypass-initialization).

To pass a `comment` to the native SDK, use the extended form:

```java
void initialize(Context context, String config, String comment)
```

The `comment` parameter is passed directly to the native Approov SDK. A string starting with `options:`, passed during the initial setup, forwards custom startup options to the native SDK. `null`, or the two-argument form, means no comment. See the [Approov SDK documentation](https://approov.io/docs/latest/approov-direct-sdk-integration/#sdk-initialization-options) for the comment values.

## isApproovServiceEnabled
Returns whether the package is enabled. Returns `true` once any `initialize` has succeeded, including in bypass mode. Returns `false` only if no `initialize` has succeeded. Use `isApproovProtectionEnabled()` to tell bypass mode from protected mode.

```java
boolean isApproovServiceEnabled()
```

`isInitialized()` is the same method under its 3.5.x name:

```java
boolean isInitialized()
```

## isApproovProtectionEnabled
Returns whether Approov protection is enabled, that is the package was initialized with an account ID. Returns `false` before initialization and in bypass mode.

```java
boolean isApproovProtectionEnabled()
```

`isApproovEnabled()` is the same method under its 3.5.x name:

```java
boolean isApproovEnabled()
```

## setServiceMutator
Installs an `ApproovServiceMutator`, which receives callbacks from `ApproovService`. A service mutator lets you customize what the package does at key points in the attestation flow. See [service mutators](ADVANCED.md#service-mutators) for the hooks and examples.

```java
void setServiceMutator(ApproovServiceMutator mutator)
```

The standard mutator is `ApproovServiceMutator.DEFAULT`, and passing `null` puts it back. Every `initialize` puts it back too, so install your mutator after `initialize`. A new mutator applies to calls processed after the call to this method.

Message signing is a mutator too, [ApproovDefaultMessageSigning](#approovdefaultmessagesigning). Installing another mutator removes it.

Three standard mutators are provided:

| Mutator | Decisions |
| :--- | :--- |
| `ApproovServiceMutator.CLOSE_FAILURE` | The 3.5.x token decisions, which are also the interface defaults. A token fetch goes ahead on `SUCCESS` (token and trace headers) and on `NO_APPROOV_SERVICE` (an empty token header, or the status with `setUseApproovStatusIfNoToken`, and any trace header). `UNKNOWN_URL` and `UNPROTECTED_URL` send the call with no Approov headers (`UNPROTECTED_URL` with its secure strings). `NO_NETWORK`, `POOR_NETWORK` and `MITM_DETECTED` throw `ApproovNetworkException`, unless `setUseApproovStatusIfNoToken` is on, when they go ahead with the status. Every other status throws `ApproovFetchStatusException`, `REJECTED` included. These failure decisions apply only to a host in the SDK pin set. A secure string is substituted on `SUCCESS`. `UNKNOWN_KEY` leaves the value as the app wrote it. For every other secure string status, the status name replaces the placeholder and the call goes ahead. |
| `ApproovServiceMutator.ALWAYS_PROCEED` | Never aborts. Every token fetch status except `UNKNOWN_URL` and `UNPROTECTED_URL` goes ahead with the Approov headers its status allows. On a failure status that is the token header with an empty token (or the status with `setUseApproovStatusIfNoToken`) and any trace header, and no secure strings. Secure strings are handled as for `CLOSE_FAILURE`. |
| `ApproovServiceMutator.DEFAULT` | Points to the release's default behaviour: `CLOSE_FAILURE`. If your app wants a fixed behaviour, name `CLOSE_FAILURE` or `ALWAYS_PROCEED` explicitly. |

```java
ApproovService.setServiceMutator(ApproovServiceMutator.ALWAYS_PROCEED);
```

A custom mutator makes the `CLOSE_FAILURE` decisions for every hook it does not override. A custom mutator may abort a call from any interceptor hook. To do so it throws an `ApproovException`, which becomes the cause of the failed call.

## getServiceMutator
Returns the service mutator that is currently installed. It is never `null`.

```java
ApproovServiceMutator getServiceMutator()
```

## setDevKey
[Sets a development key](https://approov.io/docs/latest/approov-usage-documentation/#using-a-development-key) that makes your app pass attestation. Use it when the app has to be re-signed for a test environment, and would otherwise fail attestation.

```java
void setDevKey(String devKey) throws ApproovException
```

It throws `ApproovException` if the SDK rejects the development key.

## setTokenHeader
Sets the `header` that carries the Approov token, and an optional `prefix` such as "`Bearer `".

* By default the token goes on `Approov-Token` with no prefix.
* Pass `null` or an empty string as `prefix` if you do not need one. `null` never adds the literal text "null".
* If the token fetch fails and the mutator lets the call go ahead, the header carries an empty token after the prefix. With [setUseApproovStatusIfNoToken](#setuseapproovstatusifnotoken) on, it carries the fetch status name.
* A `null` header adds no token header to any call, and logs a warning. Message signing then signs nothing.
* `initialize` puts back the default header and prefix, so call this after it.

```java
void setTokenHeader(String header, String prefix)
```

## getTokenHeader
Returns the name of the header that carries the Approov token.

```java
String getTokenHeader()
```

## getTokenPrefix
Returns the prefix, such as "Bearer ", that is added before the Approov token in its header.

```java
String getTokenPrefix()
```

## setTraceIDHeader
Sets the name of the header that carries the optional Approov TraceID debug value. The default is `Approov-TraceID`, and `initialize` puts it back. Passing `null` turns the TraceID header off. The header is sent only when the SDK gives a trace ID that is not empty.

```java
void setTraceIDHeader(String header)
```

## getTraceIDHeader
Returns the name of the header used for the Approov TraceID. Returns `null` if it is turned off.

```java
String getTraceIDHeader()
```

## setUseApproovStatusIfNoToken
Sets whether a call that goes ahead without a token carries the token fetch status in the token header. See [what happens by default](ADVANCED.md#what-happens-by-default).

* Off by default. A call that goes ahead after a failed token fetch then carries the token header with an empty token after any prefix.
* With the flag on, the token header carries the SDK fetch status name after any prefix, such as `NO_NETWORK`, `NO_APPROOV_SERVICE` or `REJECTED`. It always describes the token fetch, never a secure string fetch.
* Under `CLOSE_FAILURE`, the flag also lets `NO_NETWORK`, `POOR_NETWORK` and `MITM_DETECTED` go ahead with the status, instead of throwing `ApproovNetworkException`. Every other failure still throws.
* The token header only goes to a host in the SDK pin set. It is never sent to a host you have not added (`UNKNOWN_URL`), or to a secrets-only API added with `-noApproovToken` (`UNPROTECTED_URL`).
* `initialize` turns the flag off again, so call this after it.

```java
void setUseApproovStatusIfNoToken(boolean shouldUse)
```

## getUseApproovStatusIfNoToken
Gets whether a call that goes ahead without a token carries the token fetch status in the token header. See [setUseApproovStatusIfNoToken](#setuseapproovstatusifnotoken).

```java
boolean getUseApproovStatusIfNoToken()
```

## Deprecated header aliases
These older names still work, but are deprecated. Each one calls the method with the name that every Approov package now uses:

* `setApproovHeader(header, prefix)` calls `setTokenHeader`
* `setApproovTraceIDHeader(header)` calls `setTraceIDHeader`

## setLoggingLevel
Sets the level of the package's own logging. The levels are `ApproovLogLevel.OFF`, `ERROR`, `WARNING`, `INFO` (the default) and `DEBUG`.

Each level includes the ones before it:
* `ERROR` writes errors only.
* `WARNING` adds warnings.
* `INFO` adds information lines, such as the result of initialization.
* `DEBUG` adds the debug lines. These include the [loggable form](https://approov.io/docs/latest/approov-usage-documentation/#loggable-tokens) of each call's token, whose claims include the device ID.
* `OFF` writes nothing, not even errors.

You can set the level at any time, including before `initialize`, and `initialize` does not reset it. Passing `null` throws `IllegalArgumentException`. The Approov SDK's own logging is not affected.

You can also turn on debug logging for the `ApproovService` tag with `adb shell setprop log.tag.ApproovService DEBUG`. This raises any level except `OFF` to `DEBUG`, without a rebuild. Run `adb shell setprop log.tag.ApproovService INFO`, or reboot, to end it.

```java
void setLoggingLevel(ApproovLogLevel level)
```

## setBindingHeader
Sets a binding `header` for the [token binding](https://approov.io/docs/latest/approov-usage-documentation/#token-binding) feature (see also [token binding](ADVANCED.md#token-binding)). Choose a header whose value stays the same for most calls, such as an Authorization header.

If the `header` is present on a call, its SHA256 hash is given to Approov. The issued token can then carry the matching `pay` claim, and so be bound to that value. Your backend integration can then check it. `initialize` clears the binding header, so call this after it.

```java
void setBindingHeader(String header)
```

## addSubstitutionHeader
Adds a `header` whose value is replaced by a [secure string](https://approov.io/docs/latest/approov-usage-documentation/#secure-strings). If the header is present on a call, the package uses its value as a key to look up a secure string. The secure string then replaces the header value. See [secure strings](ADVANCED.md#secure-strings).

* `requiredPrefix` handles values with a fixed start, such as "`Bearer `" in an authorization header. Set it to `null` if you do not need one.
* If the secure string fetch returns `UNKNOWN_KEY`, the value is not a secure string key and the header is left as the app wrote it.
* If it returns any other status than `SUCCESS`, the status name goes after the prefix instead (`api-key: REJECTED`), and the call goes ahead.
* A secure string is only substituted into a call whose token fetch returned `SUCCESS` or `UNPROTECTED_URL`. Any other call keeps the placeholder.
* Before the first `initialize`, the call is ignored and logged as an error. `initialize` removes every substitution header, so call this after it.

```java
void addSubstitutionHeader(String header, String requiredPrefix)
```

## removeSubstitutionHeader
Removes a `header` you added with `addSubstitutionHeader`.

```java
void removeSubstitutionHeader(String header)
```

## addExclusionURLRegex
Adds a [regular expression](https://regex101.com/), the `urlRegex` parameter, for URLs to exclude. A call whose URL matches it receives no Approov processing from the interceptor. The URL of a call is `https://<host>/<package>.<Service>/<Method>`. See [excluding URLs](ADVANCED.md#excluding-urls).

```java
void addExclusionURLRegex(String urlRegex)
```

An invalid regular expression is logged as an error and nothing is added. No exception is thrown. `initialize` removes every exclusion, so call this after it.

Use this with *EXTREME CAUTION*, because of the way dynamic pinning works. Pin updates arrive when an Approov fetch is made. If you exclude some calls on a domain protected by Approov, those calls still use the Approov pins. But they give the pins no way to update until a call that is not excluded is made. Excluding calls can also let a connection be made before any dynamic pins have arrived from Approov. That may open the connection to a man-in-the-middle (MitM) attack.

## removeExclusionURLRegex
Removes an exclusion regular expression (`urlRegex`) you added with `addExclusionURLRegex`.

```java
void removeExclusionURLRegex(String urlRegex)
```

## precheck
Checks whether your app will pass attestation. This needs [secure strings](https://approov.io/docs/latest/approov-usage-documentation/#secure-strings) to be enabled for your account, although you do not need to set up any strings.

```java
void precheck() throws ApproovException
```

It throws `ApproovException` if the precheck fails. That is an `ApproovFetchStatusException`, with the status in `getTokenFetchStatus()`. For `REJECTED` it is an `ApproovRejectionException` with the message `precheck: REJECTED: <arc> <reasons>`.

It will probably need network access, so it may take some time. Do not call it from the UI thread.

## getDeviceID
Returns the [device ID](https://approov.io/docs/latest/approov-usage-documentation/#extracting-the-device-id) that Approov uses to identify the device the SDK is running on. Different Approov apps on the same device have different IDs. The ID may also change if the app is uninstalled and reinstalled.

```java
String getDeviceID() throws ApproovException
```

It throws `ApproovException` if the SDK cannot give the device ID.

## getServerAdjustedCurrentTimeMS
Returns the current time in milliseconds since the epoch, adjusted to the Approov servers' clock. The SDK learns the offset between the device clock and the Approov servers' clock at each attestation. Before the installation's first attestation the value is the device clock. Message signatures take their `created` and `expires` times from it, so a device whose clock is wrong still signs within the window your backend accepts.

```java
long getServerAdjustedCurrentTimeMS() throws ApproovException
```

It throws `ApproovException` if the SDK call fails.

## setDataHashInToken
Sets the [token binding](https://approov.io/docs/latest/approov-usage-documentation/#token-binding) hash directly, for the Approov tokens fetched after it. The data is hashed on the device and never sent to the Approov cloud service. This is an alternative to `setBindingHeader`. Do not use both at the same time.

```java
void setDataHashInToken(String data) throws ApproovException
```

It throws `ApproovException` if there was a problem changing the data hash.

## fetchToken
Fetches an Approov token for the given `url`. Use it where the interceptor cannot add the token for you. Never cache the returned token in your app. Call this method each time you need one.

```java
String fetchToken(String url) throws ApproovException
```

It throws `ApproovException` if the token fetch fails. When the fetch did not succeed, that is an `ApproovFetchStatusException`, with the status in `getTokenFetchStatus()`. It may need network access, so do not call it from the UI thread.

## getMessageSignature
Deprecated: use `getAccountMessageSignature` instead. It returns the same value as `getAccountMessageSignature`, and throws `ApproovException` with the message `getMessageSignature: no signature available` where that method returns `null`. The first call in your app's process logs a deprecation warning.

```java
String getMessageSignature(String message) throws ApproovException
```

## getAccountMessageSignature
Returns the [account message signature](https://approov.io/docs/latest/approov-usage-documentation/#account-message-signing) for the given message, as a base64 encoded string.

It uses a signing key specific to your account. The SDK receives this key after a successful fetch, if the feature is enabled for your account. If attestation failed, the key it receives is random, so the signature will be wrong. Always include an Approov token in the message you sign, and send the token alongside the signature, to prevent replay attacks.

```java
String getAccountMessageSignature(String message)
```

It returns `null` if no signature is available, because there has been no fetch yet or the feature is not enabled. It also returns `null`, and logs an error, while protection is not enabled.

## getInstallMessageSignature
Returns the [install message signature](https://approov.io/docs/latest/approov-usage-documentation/#installation-message-signing) for the given message. It is returned as the base64 encoding of the signature in ASN.1 DER format.

It uses a signing key specific to this installation of the app. Always include an Approov token in the message you sign, and send the token alongside the signature, to prevent replay attacks.

```java
String getInstallMessageSignature(String message)
```

It returns `null` if no signature is available, for example because the device does not support key pair generation. It also returns `null`, and logs an error, while protection is not enabled.

## fetchSecureString
Fetches the [secure string](https://approov.io/docs/latest/approov-usage-documentation/#secure-strings) with the given `key`, or defines a new one.

* With `newDef` set to `null`, it looks up the secure string. It returns `null` if no secure string is defined for `key`.
* With `newDef` not `null`, it may define a secure string for this particular app instance. It then returns the new value as the secure string.
* An empty string as `newDef` removes the entry.

Never cache the returned string in your app. Call this method each time you need it.

```java
String fetchSecureString(String key, String newDef) throws ApproovException
```

It throws `ApproovException` if the secure string fetch fails. When the fetch did not succeed, that is an `ApproovFetchStatusException`, with the status in `getTokenFetchStatus()`. For `REJECTED` it is an `ApproovRejectionException`, with the ARC and rejection reasons. It may need network access, so do not call it from the UI thread.

## fetchCustomJWT
Fetches a [custom JWT](https://approov.io/docs/latest/approov-usage-documentation/#custom-jwts) with the given `payload`, which is a marshaled JSON string.

```java
String fetchCustomJWT(String payload) throws ApproovException
```

It throws `ApproovException` if the custom JWT fetch fails. When the fetch did not succeed, that is an `ApproovFetchStatusException`, with the status in `getTokenFetchStatus()`. For `REJECTED` it is an `ApproovRejectionException`, with the ARC and rejection reasons. It may need network access, so do not call it from the UI thread.

## getLastARC
Returns the [Attestation Response Code](https://approov.io/docs/latest/approov-usage-documentation/#attestation-response-code) (ARC) from the most recent fetch this package made. The fetch can be a token, secure string or custom JWT fetch, from the interceptor or from a direct method.

It returns an empty string if:
* no fetch has been made since the last `initialize`, which clears it
* the last fetch produced no ARC
* ARC is not enabled for your account

It makes no SDK call and does no fetch. You can read it after a rejected call and match it up with your backend.

```java
String getLastARC()
```

## setInstallAttributes
Sets an [install attributes token](https://approov.io/docs/latest/approov-usage-documentation/#application-installation-attributes), which is sent to the server and associated with this app installation for future Approov token fetches. The token must be signed, within its expiry time, and bound to the device ID of this installation.

```java
void setInstallAttributes(String attrs) throws ApproovException
```

It throws `ApproovException` if the SDK refuses the attributes.

`setInstallAttrsInToken(attrs)` does the same under its 3.5.x name:

```java
void setInstallAttrsInToken(String attrs) throws ApproovException
```

# Extension classes

The classes below complete the public API of the package. See [ADVANCED.md](ADVANCED.md) for when you need them.

## ApproovChannelBuilder

A `ManagedChannelBuilder` that builds a TLS channel on `grpc-okhttp`. The channel checks the connection to each of your Approov API domains (see [connection validation](ADVANCED.md#connection-validation)).

| Member | Meaning |
| :--- | :--- |
| `static ApproovChannelBuilder forAddress(String host, int port)` | a builder for `host:port`. An IPv6 literal is put in brackets |
| `static ApproovChannelBuilder forTarget(String target)` | a builder for a gRPC target string |
| `static ApproovChannelBuilder forTarget(String target, ChannelCredentials creds)` | deprecated and not supported. It always throws `UnsupportedOperationException`, as channel credentials replace the TLS setup that checks the Approov pins |
| `ApproovChannelBuilder(String target)` | the same as `forTarget(String target)` |
| `ApproovChannelBuilder(String target, ChannelCredentials creds)` | deprecated and not supported, as `forTarget(String target, ChannelCredentials creds)` is not |
| `directExecutor()`, `executor(Executor)`, `intercept(ClientInterceptor...)`, `intercept(List<ClientInterceptor>)`, `userAgent(String)`, `overrideAuthority(String)`, `decompressorRegistry(DecompressorRegistry)`, `compressorRegistry(CompressorRegistry)`, `idleTimeout(long, TimeUnit)` | passed to the underlying `OkHttpChannelBuilder`. Each returns the builder |
| `nameResolverFactory(NameResolver.Factory)` | deprecated in gRPC. Passed to the underlying `OkHttpChannelBuilder` |
| `offloadExecutor`, `addTransportFilter`, `useTransportSecurity`, `defaultLoadBalancingPolicy`, `maxInboundMessageSize`, `maxInboundMetadataSize`, `keepAliveTime`, `keepAliveTimeout`, `keepAliveWithoutCalls`, `enableRetry`, `disableRetry`, `maxRetryAttempts`, `maxHedgedAttempts`, `retryBufferSize`, `perRpcBufferLimit`, `setBinaryLog`, `maxTraceEvents`, `proxyDetector`, `defaultServiceConfig`, `disableServiceConfigLookUp` | passed to the underlying `OkHttpChannelBuilder` |
| `usePlaintext()` | not supported. It throws `UnsupportedOperationException`, as a channel without TLS gets no Approov protection |
| `ManagedChannel build()` | builds the channel |

## ApproovClientInterceptor

A gRPC `ClientInterceptor` that adds the Approov protection to the metadata of each call.

```java
ApproovClientInterceptor(Channel channel)
```

It takes the host and the port of the calls from `channel.authority()`. It gives the RPC path, `/<package>.<Service>/<Method>`, to message signing and to the exclusion check. It throws `IllegalArgumentException` if the authority is not valid.

The interceptor adds call credentials to each call, in place of the call credentials your app set. They apply your app's call credentials first, so the Approov processing also sees the metadata those credentials add, after the metadata of the call, in the order gRPC sends them. A token binding header, a secure string placeholder or an `Authorization` header from your call credentials is then bound, substituted or signed. They add the Approov protection when gRPC opens the stream of the call, because only then can the package see if the call uses TLS. The SDK gets the URL `https://<host>[:<port>]` for a call with TLS and `http://<host>[:<port>]` for a call without TLS. A call without TLS gets no Approov change. For your API domains, the SDK gives `BAD_URL`, so `CLOSE_FAILURE` fails the call. Make sure that the interceptor runs after each interceptor that sets call credentials or reads the call metadata.

## ApproovServiceMutator

An interface with default methods, which you install with `setServiceMutator`. Its interceptor defaults are the `CLOSE_FAILURE` decisions, the same as in 3.5.x. See [service mutators](ADVANCED.md#service-mutators).

Every `handleInterceptor...` hook declares `ApproovException`, and a mutator aborts a call by throwing one. Anything else a hook throws, such as a `NullPointerException`, also fails the call. The package converts it to an `ApproovException` that names the hook, with the original exception as its cause, and logs an error.

| Method | Default decision |
| :--- | :--- |
| `boolean handleInterceptorShouldProcessRequest(ApproovRequest) throws ApproovException` | `false` if `https://<host><path>` matches an exclusion regex, else `true` |
| `boolean handleInterceptorFetchTokenResult(TokenFetchResult, String url) throws ApproovException` | `true` for `SUCCESS` (token and trace headers) and `NO_APPROOV_SERVICE` (an empty token header, or the status, and any trace header). `false` for `UNKNOWN_URL` and `UNPROTECTED_URL` (no Approov headers). Throws `ApproovNetworkException` for `NO_NETWORK`, `POOR_NETWORK` and `MITM_DETECTED`, or returns `true` for them when `setUseApproovStatusIfNoToken` is on. Throws `ApproovFetchStatusException` for every other status, with the message `Approov token fetch for <host>: <status>`. `url` is the host of the call. For a failure status on a host that is not in the SDK pin set, the answer is ignored and the call goes out untouched. An exception from the standard decisions is ignored there too. Only your own exception aborts it |
| `boolean handleInterceptorHeaderSubstitutionResult(TokenFetchResult, String header) throws ApproovException` | Consulted only on a `SUCCESS` or `UNPROTECTED_URL` call. `true` for `SUCCESS`. `false` for every other status. The status name then replaces the placeholder, after any required prefix, and the call goes ahead. `UNKNOWN_KEY` leaves the value. Never throws |
| `ApproovRequest handleInterceptorProcessedRequest(ApproovRequest, ApproovRequestMutations) throws ApproovException` | returns the request unchanged. `ApproovDefaultMessageSigning` signs here |
| `boolean handlePinningShouldProcessRequest(String hostname)` | `true`. This package does not call it |
| `void handlePrecheckResult(TokenFetchResult) throws ApproovException` | throws for every status except `SUCCESS` and `UNKNOWN_KEY` |
| `void handleFetchTokenResult(TokenFetchResult) throws ApproovException` | throws for every status except `SUCCESS` |
| `void handleFetchSecureStringResult(TokenFetchResult, String operation, String key) throws ApproovException` | throws for every status except `SUCCESS` and `UNKNOWN_KEY` |
| `void handleFetchCustomJWTResult(TokenFetchResult) throws ApproovException` | throws for every status except `SUCCESS` |
| `static boolean isNetworkFailure(TokenFetchStatus)` | `true` for `NO_NETWORK`, `POOR_NETWORK`, `MITM_DETECTED` |

| Constant | Meaning |
| :--- | :--- |
| `CLOSE_FAILURE` | an instance with these defaults |
| `ALWAYS_PROCEED` | Never aborts. `handleInterceptorFetchTokenResult` returns `false` for `UNKNOWN_URL` and `UNPROTECTED_URL`, and `true` for every other status |
| `DEFAULT` | It points to the release's default behaviour: `CLOSE_FAILURE`. If your app wants a fixed behaviour, name `CLOSE_FAILURE` or `ALWAYS_PROCEED` explicitly |

The standard mutators do not sign. [ApproovDefaultMessageSigning](#approovdefaultmessagesigning) is the mutator that signs.

## ApproovServiceMutator.ApproovRequest

The gRPC call that the hooks receive. The interceptor changes its metadata in place.

| Member | Meaning |
| :--- | :--- |
| `ApproovRequest(String hostname, String path, Metadata headers)` | a request with no known port |
| `ApproovRequest(String hostname, int port, String path, Metadata headers)` | a request |
| `String getHostname()` | the host of the call |
| `int getPort()` | the port of the channel, or `-1` if not known |
| `String getPath()` | the RPC path, `/<package>.<Service>/<Method>`, or `null` |
| `Metadata getHeaders()` | the metadata of the call |

## ApproovRequestMutations

Passed to `handleInterceptorProcessedRequest`. It describes what the interceptor did to the call.

| Method | Meaning |
| :--- | :--- |
| `String getTokenHeaderKey()` | name of the token header added, or `null` if none |
| `String getTraceIDHeaderKey()` | name of the trace header added, or `null` |
| `List<String> getSubstitutionHeaderKeys()` | headers whose values were replaced by secure strings, or `null`. A header that carries a fetch status instead of its placeholder is not listed |
| `void setTokenHeaderKey(String)`, `void setTraceIDHeaderKey(String)`, `void setSubstitutionHeaderKeys(List<String>)` | used by the interceptor. A mutator only needs to read the object |

## ApproovLogLevel

The levels for [setLoggingLevel](#setlogginglevel): `OFF`, `ERROR`, `WARNING`, `INFO` and `DEBUG`.

## ApproovDefaultMessageSigning

The message signing service mutator. Install it with `setServiceMutator` to sign calls (RFC 9421). See [message signing](ADVANCED.md#message-signing).

```java
ApproovService.setServiceMutator(new ApproovDefaultMessageSigning().setDefaultFactory(
        ApproovDefaultMessageSigning.generateDefaultSignatureParametersFactory()));
```

Every call that carries the Approov token header is signed after all the other changes the package makes. That includes a call to one of your Approov API domains that goes ahead after a failed token fetch. Its token header holds an empty token or the status.

Signing is off unless you install it. The signer makes the interface default decisions, the same as `CLOSE_FAILURE`. Installing another mutator, passing `null` to `setServiceMutator` or calling `initialize` removes it. To sign under other decisions, use `combined(decisions)`, or call the signer from your own mutator (see [sign with other decisions](ADVANCED.md#sign-with-other-decisions)).

A signature that cannot be produced is left out, and the call goes ahead with the other one, or unsigned. Only an unsupported signature algorithm fails the call.

| Member | Meaning |
| :--- | :--- |
| `ApproovDefaultMessageSigning()` | a signer with no factory, which signs nothing until you set one |
| `ApproovDefaultMessageSigning setDefaultFactory(SignatureParametersFactory)` | the factory for every host without one of its own. Returns the signer |
| `ApproovDefaultMessageSigning putHostFactory(String hostName, SignatureParametersFactory)` | the factory for one host. Returns the signer |
| `ApproovRequest handleInterceptorProcessedRequest(ApproovRequest, ApproovRequestMutations) throws ApproovException` | signs the call. A mutator that calls it from its own `handleInterceptorProcessedRequest` makes its changes first |
| `protected SignatureParameters buildSignatureParameters(ApproovGRPCComponentProvider, ApproovRequestMutations)` | the override point for choosing parameters per call. The default builds them with the factory for the host of the call. Returning `null` leaves the call unsigned |
| `static SignatureParametersFactory generateDefaultSignatureParametersFactory()` | The default factory. It produces the install signature only. It covers `@method`, `@target-uri`, the token and trace headers, and `Authorization` when present. It adds `created` and a 15 second `expires` |
| `static SignatureParametersFactory generateDefaultSignatureParametersFactory(SignatureParameters base)` | as above, over a custom base set of components |
| `static ApproovDefaultMessageSigning combined()` | a signer whose default factory adds both the install and the account signature. It makes the `ApproovServiceMutator.DEFAULT` decisions |
| `static ApproovDefaultMessageSigning combined(ApproovServiceMutator decisions)` | as `combined()`, but it makes the decisions of `decisions`, for example `ApproovServiceMutator.ALWAYS_PROCEED`. Each call returns a new signer. Throws `IllegalArgumentException` if `decisions` is `null` |
| `DIGEST_SHA256`, `DIGEST_SHA512` | body digest algorithms. gRPC has no body that the interceptor can see, so the package computes no body digest |
| `ALG_ES256`, `ALG_HS256` | signature algorithms (`ecdsa-p256-sha256`, `hmac-sha256`) |
| `protected ApproovGRPCComponentProvider` | the view of the call passed to `buildSignatureParameters`. The method is `POST`, the scheme is `https`, and there is no query and no body |

## ApproovDefaultMessageSigning.SignatureParametersFactory

Builds the signature parameters for each call. All setters return the factory, so you can chain them. Configure a factory fully before you pass it to `setDefaultFactory` or `putHostFactory`.

| Method | Meaning |
| :--- | :--- |
| `setBaseParameters(SignatureParameters)` | components that are always covered |
| `setUseInstallMessageSigning()` | produce the install signature only. The default factory starts in this state |
| `setUseAccountMessageSigning()` | produce the account signature only |
| `setUseInstallAndAccountMessageSigning()` | produce both, as the members `install` and `account` of the same headers |
| `setAddCreated(boolean)` | add the `created` parameter, the signing time from [getServerAdjustedCurrentTimeMS](#getserveradjustedcurrenttimems) |
| `setExpiresLifetime(long seconds)` | add `expires` this many seconds after `created`. `0` leaves it out |
| `setAddApproovTokenHeader(boolean)` | cover the token header |
| `setAddApproovTraceIDHeader(boolean)` | cover the trace header when present |
| `addOptionalHeaders(String...)` | cover these headers when present |
| `setBodyDigestConfig(String algorithm, boolean required)` | gRPC has no body that the interceptor can see, so leave the body digest unset |

## Supporting signing classes

The packages `io.approov.util.grpc.sig` (`ComponentProvider`, `SignatureBaseBuilder` and `SignatureParameters`) and `io.approov.util.grpc.http.sfv` (the RFC 8941 structured field values, such as `StringItem`, `Dictionary` and `InnerList`) are public because the signing extension points use them. `SignatureParameters` holds the covered components and the parameters of one signature, for example `addComponentIdentifier(ComponentProvider.DC_METHOD)`. Your app needs these classes only in a subclass of the signer or in a custom factory.
