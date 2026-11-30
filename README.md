# Approov Package for gRPC on Android

![Java](https://img.shields.io/badge/Java-8%2B-007396?logo=openjdk&logoColor=white)
![Android](https://img.shields.io/badge/Android-minSdk%2023-3DDC84?logo=android&logoColor=white)
![Maven Central](https://img.shields.io/maven-central/v/io.approov/service.grpc?logo=apachemaven&logoColor=white&label=Maven%20Central)
![Message Signing](https://img.shields.io/badge/Message%20Signing-RFC%209421-1f6feb)
![Build](https://github.com/approov/approov-service-android-java-grpc/actions/workflows/build_and_test.yml/badge.svg)

This package adds [Approov](https://www.approov.io) to an Android app that uses [gRPC-Java](https://github.com/grpc/grpc-java). After you initialize it, the package adds an Approov token to each gRPC call that your app makes to your API domains through an `ApproovClientInterceptor`. The token, a signed JWT, provides proof of attestation. Your backend checks it to decide whether to accept or reject the call. A valid token shows that the call came from a genuine, unmodified copy of your app on a device that passed Approov's checks.

The package also checks the TLS connection to each of your API domains, when you build the channel with `ApproovChannelBuilder`. A connection goes ahead only if both the operating system and your Approov account configuration trust it. [Connection validation](ADVANCED.md#connection-validation) has the details.

## BEFORE YOU START

You need:

* an Approov account, trial or paid, and its [account ID](#your-account-id)
* your API domains [added to Approov](https://docs.approov.io/getting-started/add-api-domains/). The package adds a token only to calls to these domains.

Then follow the steps below. Each step makes the next one possible:

1. [Add the dependency](#adding-the-dependency). This gives your app `ApproovService`.
2. [Initialize](#initializing) `ApproovService` with your account ID. This turns on Approov protection.
3. [Make your calls](#making-calls) through a channel from `ApproovChannelBuilder` and a stub with `ApproovClientInterceptor`. Your calls to your API domains then carry a token.
4. [Look in the debug log](ADVANCED.md#diagnostics) to see that each call carries a token.
5. [Register your app and check tokens on your backend](#next-steps). Until your backend checks the token, your API is not protected.

Optional features are in [ADVANCED.md](ADVANCED.md). Every method is in [REFERENCE.md](REFERENCE.md). A step-by-step example is in the [gRPC quickstart](https://github.com/approov/quickstart-android-java-grpc).

## ADDING THE DEPENDENCY

Make sure `mavenCentral()` is in your repositories. Then add the package to your app's Gradle dependencies:

```groovy
implementation("io.approov:service.grpc:3.7.0")
implementation("io.grpc:grpc-okhttp:1.69.0")
```

Your app uses gRPC types, such as `ManagedChannel`, so declare gRPC in your app too. The package is built against `grpc-okhttp` 1.69.0. Gradle uses the highest gRPC version that anything in your app asks for. Keep all your `io.grpc` artifacts, such as `grpc-stub`, on the same version.

The package supports Android 6.0 (API level 23) and later. It depends on the Approov Android SDK 3.7.0.

Add these permissions to your app manifest:

```xml
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
<uses-permission android:name="android.permission.INTERNET" />
```

If the manifest merge reports a conflict on `application@label`, add `tools:replace="android:label"` to your `<application>` element. The `tools` prefix needs `xmlns:tools="http://schemas.android.com/tools"` on the `<manifest>` element.

If your app targets Android 11 (API level 30) or later, read [Targeting Android 11 and above](https://approov.io/docs/latest/approov-usage-documentation/#targeting-android-11-and-above).

Next, [initialize the package](#initializing).

## INITIALIZING

Initialize `ApproovService` once, when your app starts, with your Approov account ID. Do this in the `onCreate` method of your `Application` class. A gRPC call through `ApproovClientInterceptor` before `initialize` fails.

```java
import android.util.Log;
import io.approov.service.grpc.ApproovService;

public class YourApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        try {
            // your Approov account ID, from your onboarding email or "approov sdk -getConfigString"
            ApproovService.initialize(getApplicationContext(), "<your-approov-account-id>");
            if (ApproovService.isApproovServiceEnabled() && ApproovService.isApproovProtectionEnabled())
                Log.i("YourApp", "Approov initialized; deviceID=" + ApproovService.getDeviceID());
        } catch (Exception e) {
            // the value passed was not a valid account ID; run without Approov rather than not at all
            Log.e("YourApp", "Approov account ID rejected; starting in bypass mode", e);
            ApproovService.initialize(getApplicationContext(), "");
        }
        // then configure, after initialize (which resets the configuration) and before the
        // app makes protected calls; only the settings your app uses, for example:
        // ApproovService.setTokenHeader("authorization", "Bearer ");
        // ApproovService.addSubstitutionHeader("api-key", null);
    }
}
```

About this example:

* `initialize` throws if the account ID is not valid or is different from the one in use. The `catch` block then starts the package in **bypass mode**, by initializing with `""`. In bypass mode the package sends calls without Approov protection. You can also use bypass mode as a feature flag: initialize with `""` to start your app without Approov.
* Logging the installation device ID is optional. Approov identifies an installation only by its device ID. Log it next to your own user or session ID for correlation.
* Make your configuration calls after `initialize`, before the app makes protected calls. Each `initialize` resets the configuration to its defaults, so the package loses a setting made before it. See [initialize, then configure](ADVANCED.md#initialize-then-configure).

### Your account ID

Your account ID is in your onboarding email. The Approov CLI also shows it at any time, which calls it the SDK config string:

```sh
approov sdk -getConfigString
```

The account ID is the same for every app in your account, and it is not a secret. The whole value must reach the app unchanged, including its punctuation.

When the package is initialized, [make your calls](#making-calls) through it.

## MAKING CALLS

Build the channel with `ApproovChannelBuilder` in place of `ManagedChannelBuilder`. This gives a TLS channel that checks the connection to your API domains. Then add an `ApproovClientInterceptor` to each stub that makes calls you want to protect:

```java
import io.approov.service.grpc.ApproovChannelBuilder;
import io.approov.service.grpc.ApproovClientInterceptor;
import io.grpc.ManagedChannel;

ManagedChannel channel = ApproovChannelBuilder.forAddress("grpc.example.com", 443).build();
ExampleGrpc.ExampleBlockingStub stub = ExampleGrpc.newBlockingStub(channel)
        .withInterceptors(new ApproovClientInterceptor(channel));
```

The interceptor adds the Approov token to the metadata of each call that uses TLS. It can also replace header values with [secure strings](ADVANCED.md#secure-strings). A call without TLS to one of your API domains fails. With `ApproovServiceMutator.ALWAYS_PROCEED`, it goes out with no Approov change.

## CUSTOMIZING THE BEHAVIOUR

[ADVANCED.md](ADVANCED.md) explains how the package behaves and how to customize it:

* [What each call carries](ADVANCED.md#what-each-call-carries), and [what happens when a token fetch fails](ADVANCED.md#what-happens-by-default). By default, a call fails if the device has a network problem. It goes ahead with an empty token header if the app cannot reach the Approov service.
* [Service mutators](ADVANCED.md#service-mutators), which change those decisions. For example, a mutator can send calls without a valid token. It can also fail a call on chosen errors.
* [Message signing](ADVANCED.md#message-signing), which you install with one call, for example `ApproovDefaultMessageSigning.combined(ApproovServiceMutator.ALWAYS_PROCEED)`. Your backend can check the install signature only if the Approov token carries the install public key, which you turn on for your account with `approov policy -setInstallPubKey on` (see [installation message signing](https://docs.approov.io/operations/message-signing/installation/)).
* [Header names](ADVANCED.md#header-names), [secure strings](ADVANCED.md#secure-strings), [token binding](ADVANCED.md#token-binding) and [excluded URLs](ADVANCED.md#excluding-urls)
* [Diagnostics](ADVANCED.md#diagnostics), which show the result of each token fetch in the log

Then continue with the [next steps](#next-steps).

## NEXT STEPS

1. [Register your app's signing certificate](https://docs.approov.io/getting-started/add-app-signing-certificates/), so that your release builds pass attestation.
2. [Check tokens on your backend](https://docs.approov.io/getting-started/integrate-backend/), and signatures if you installed message signing. This is the step that protects your API.
3. [Go live](https://docs.approov.io/getting-started/go-live/). Monitor first, then let your backend reject calls without a valid token.

## UPGRADING FROM 3.5.x

Read the [changelog](CHANGELOG.md) for the full list of changes. Test your app and backend together.

### Code changes

* Put `initialize` in a `try`/`catch` block, as in [initializing](#initializing). In 3.5.x, `initialize` logged an account ID that was not valid or was different, and returned. Now the exception of the SDK reaches your code. A `null` context or a `null` account ID throws `IllegalArgumentException`. Pass `""` for bypass mode.
* `setProceedOnNetworkFail` is removed. In 3.5.3, `setProceedOnNetworkFail(true)` let a call go ahead without a token after a network failure. In 3.5.4 it had no effect. To go ahead now, install `ApproovServiceMutator.ALWAYS_PROCEED` or turn on `setUseApproovStatusIfNoToken(true)`.
* `prefetch` is removed. The SDK does the prefetch itself.
* If your code imports the message signing helper classes, change `io.approov.util.sig` to `io.approov.util.grpc.sig` and `io.approov.util.http.sfv` to `io.approov.util.grpc.http.sfv`.
* Optional: change `setApproovHeader` to `setTokenHeader`, `getMessageSignature` to `getAccountMessageSignature`, and a `catch` of `ApproovNetworkException` to `ApproovFetchStatusException`. The old names still work, but are deprecated.

Your backend can now receive a token header with an empty token, or a status name in place of a secure string. See [what each call carries](ADVANCED.md#what-each-call-carries).
