//
// MIT License
//
// Copyright (c) 2016-present, Approov Ltd.
//
// Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated documentation files
// (the "Software"), to deal in the Software without restriction, including without limitation the rights to use, copy, modify, merge,
// publish, distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is furnished to do so,
// subject to the following conditions:
//
// The above copyright notice and this permission notice shall be included in all copies or substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
// MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR
// ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH
// THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.


package io.approov.service.grpc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import com.criticalblue.approovsdk.Approov;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Collections;
import java.util.List;

import io.grpc.Metadata;

/**
 * The initialize contract. The layer stores and compares no account ID: it forwards every
 * non-empty initialize to the SDK with the comment unchanged, lets the SDK judge repeats, and
 * rethrows any SDK exception with its own state untouched. Every initialize that is not ignored
 * (a non-empty config that the SDK accepts, a repeat of the same config included, or bypass mode
 * the first time) resets the configuration to its defaults, the service mutator included, while
 * the logging level is kept. An empty config once protection is enabled is ignored and resets
 * nothing. The SDK is the mini SDK, and RecordingSdk records what reaches it.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class InitializeContract370Test extends RequestPathTestBase {
    // the mutator that configureEverything installs, which is message signing, so that a reset of
    // the mutator also turns message signing off
    private final ApproovDefaultMessageSigning mutator = new ApproovDefaultMessageSigning()
            .setDefaultFactory(ApproovDefaultMessageSigning.generateDefaultSignatureParametersFactory());

    // a substitution header can only be added once the service layer is initialized
    private boolean substitutionAdded;

    private void configureEverything() {
        ApproovService.setTokenHeader("X-Approov", "Bearer ");
        ApproovService.setTraceIDHeader(null);
        ApproovService.setUseApproovStatusIfNoToken(true);
        ApproovService.setBindingHeader("authorization");
        ApproovService.addSubstitutionHeader("Api-Key", "Key ");
        substitutionAdded = ApproovService.isApproovServiceEnabled();
        ApproovService.addExclusionURLRegex("^https://excluded\\.example\\.com/");
        ApproovService.setServiceMutator(mutator);
        ApproovService.recordLastARC(result(Approov.TokenFetchStatus.SUCCESS, "", "CONFIGUREDARC"));
        ApproovService.setLoggingLevel(ApproovLogLevel.ERROR);
    }

    private void assertConfiguredEverything() {
        assertEquals("X-Approov", ApproovService.getTokenHeader());
        assertEquals("Bearer ", ApproovService.getTokenPrefix());
        assertNull(ApproovService.getTraceIDHeader());
        assertTrue(ApproovService.getUseApproovStatusIfNoToken());
        assertEquals("authorization", ApproovService.getBindingHeader());
        assertEquals(substitutionAdded ? Collections.singletonMap("Api-Key", "Key ")
                : Collections.<String, String>emptyMap(), ApproovService.getSubstitutionHeaders());
        assertEquals(Collections.singleton("^https://excluded\\.example\\.com/"),
                ApproovService.getExclusionURLRegexs().keySet());
        assertSame(mutator, ApproovService.getServiceMutator());
        assertEquals("CONFIGUREDARC", ApproovService.getLastARC());
        assertEquals(ApproovLogLevel.ERROR, ApproovLog.getLevel());
    }

    // every setting configureEverything changed is back to its default, except the logging level
    private void assertDefaultConfiguration() {
        assertEquals("Approov-Token", ApproovService.getTokenHeader());
        assertEquals("", ApproovService.getTokenPrefix());
        assertEquals("Approov-TraceID", ApproovService.getTraceIDHeader());
        assertFalse(ApproovService.getUseApproovStatusIfNoToken());
        assertNull(ApproovService.getBindingHeader());
        assertTrue(ApproovService.getSubstitutionHeaders().isEmpty());
        assertTrue(ApproovService.getExclusionURLRegexs().isEmpty());
        assertSame(ApproovServiceMutator.DEFAULT, ApproovService.getServiceMutator());
        assertFalse("message signing is off", ApproovService.getServiceMutator() instanceof ApproovDefaultMessageSigning);
        assertEquals("", ApproovService.getLastARC());
        assertEquals("the logging level is not reset", ApproovLogLevel.ERROR, ApproovLog.getLevel());
    }

    private void assertNoFetch() {
        List<String> calls = sdk.snapshot();
        for (String call : calls)
            assertFalse("the layer starts no fetch: " + calls, call.startsWith("fetch"));
    }

    // ---- arguments ----

    @Test
    public void aNullContextIsRejectedWithNoStateChange() {
        assertThrows(IllegalArgumentException.class, () -> ApproovService.initialize(null, CONFIG));
        assertThrows(IllegalArgumentException.class, () -> ApproovService.initialize(null, "", null));
        assertFalse(ApproovService.isApproovServiceEnabled());
        assertFalse(ApproovService.isApproovProtectionEnabled());
        assertEquals(Collections.<String>emptyList(), sdk.snapshot());
    }

    @Test
    public void aNullConfigIsRejectedWithNoStateChange() {
        assertThrows(IllegalArgumentException.class, () -> ApproovService.initialize(context, null));
        assertThrows(IllegalArgumentException.class, () -> ApproovService.initialize(context, null, "comment"));
        assertFalse(ApproovService.isApproovServiceEnabled());
        assertEquals(Collections.<String>emptyList(), sdk.snapshot());
    }

    @Test
    public void aNullContextAndANullConfigAfterAValidInitializeChangeNothing() {
        ApproovService.initialize(context, CONFIG);
        configureEverything();
        sdk.calls.clear();

        assertThrows(IllegalArgumentException.class, () -> ApproovService.initialize(null, CONFIG));
        assertThrows(IllegalArgumentException.class, () -> ApproovService.initialize(context, null));

        assertTrue(ApproovService.isApproovProtectionEnabled());
        assertConfiguredEverything();
        assertEquals(Collections.<String>emptyList(), sdk.snapshot());
    }

    // ---- forwarding ----

    @Test
    public void initializeForwardsConfigAndCommentAndEnablesBothFlags() {
        ApproovService.initialize(context, CONFIG, "first-comment");

        assertEquals(1, sdk.count("initialize"));
        assertEquals(CONFIG, sdk.lastInitializeConfig);
        assertEquals("first-comment", sdk.lastInitializeComment);
        assertTrue(ApproovService.isApproovServiceEnabled());
        assertTrue(ApproovService.isApproovProtectionEnabled());
        assertNoFetch();
    }

    @Test
    public void initializeWithoutACommentForwardsANullComment() {
        ApproovService.initialize(context, CONFIG);

        assertEquals(1, sdk.count("initialize"));
        assertNull(sdk.lastInitializeComment);
    }

    @Test
    public void anEmptyCommentIsForwardedAsEmpty() {
        ApproovService.initialize(context, CONFIG, "");

        assertEquals("", sdk.lastInitializeComment);
    }

    @Test
    public void theFirstSuccessfulInitializeSetsTheUserPropertyOnce() {
        ApproovService.initialize(context, CONFIG);
        assertEquals(1, sdk.count("setUserProperty"));
        assertTrue(sdk.snapshot().toString(),
                sdk.snapshot().contains("setUserProperty:approov-service-grpc/" + BuildConfig.APPROOV_SERVICE_VERSION));

        ApproovService.initialize(context, CONFIG);
        assertEquals("a repeat sets no property again", 1, sdk.count("setUserProperty"));
    }

    @Test
    public void aRepeatOfTheSameConfigAndCommentIsForwardedAndResetsTheConfiguration() {
        ApproovService.initialize(context, CONFIG, "comment");
        configureEverything();
        sdk.calls.clear();

        // the SDK reports "already initialized", which is success
        ApproovService.initialize(context, CONFIG, "comment");

        assertEquals("the repeat is forwarded, the SDK is the judge, and nothing else is called",
                Collections.singletonList("initialize"), sdk.snapshot());
        assertTrue(ApproovService.isApproovServiceEnabled());
        assertTrue(ApproovService.isApproovProtectionEnabled());
        assertDefaultConfiguration();
    }

    @Test
    public void aSuccessfulInitializeResetsTheServiceMutator() {
        ApproovService.initialize(context, CONFIG);
        ApproovService.setServiceMutator(ApproovServiceMutator.ALWAYS_PROCEED);

        ApproovService.initialize(context, CONFIG);

        assertSame(ApproovServiceMutator.DEFAULT, ApproovService.getServiceMutator());
    }

    // ---- configuration set before and after initialize ----

    @Test
    public void configurationSetBeforeTheFirstInitializeIsReset() {
        configureEverything();

        ApproovService.initialize(context, CONFIG);

        assertTrue(ApproovService.isApproovProtectionEnabled());
        assertDefaultConfiguration();
    }

    @Test
    public void configurationSetBeforeTheFirstBypassInitializeIsReset() {
        configureEverything();

        ApproovService.initialize(context, "");

        assertTrue(ApproovService.isApproovServiceEnabled());
        assertFalse(ApproovService.isApproovProtectionEnabled());
        assertDefaultConfiguration();
    }

    @Test
    public void configurationIsResetOnUpgradeFromBypassToProtected() {
        ApproovService.initialize(context, "");
        configureEverything();

        ApproovService.initialize(context, CONFIG);

        assertTrue(ApproovService.isApproovProtectionEnabled());
        assertDefaultConfiguration();
    }

    @Test
    public void configurationSetAfterInitializeIsKept() {
        ApproovService.initialize(context, CONFIG);
        configureEverything();

        assertConfiguredEverything();
    }

    // ---- SDK rejections propagate unchanged and change nothing ----

    @Test
    public void aDifferentConfigPropagatesTheSdkExceptionAndChangesNothing() {
        ApproovService.initialize(context, CONFIG);
        configureEverything();
        sdk.calls.clear();

        assertThrows(IllegalStateException.class, () -> ApproovService.initialize(context, OTHER_CONFIG));

        assertEquals(OTHER_CONFIG, sdk.lastInitializeConfig);
        assertTrue(ApproovService.isApproovServiceEnabled());
        assertTrue(ApproovService.isApproovProtectionEnabled());
        assertConfiguredEverything();
        assertNoFetch();
    }

    @Test
    public void aRejectedConfigLeavesTheSdkAndTheLayerWorking() throws Exception {
        loadScenario();
        ApproovService.initialize(context, CONFIG);
        assertThrows(IllegalStateException.class, () -> ApproovService.initialize(context, OTHER_CONFIG));

        // the rejection is not sticky: the original account is accepted again and calls are protected
        ApproovService.initialize(context, CONFIG);
        assertTrue(ApproovService.isApproovProtectionEnabled());
        assertEquals(3, sdk.count("initialize"));
        Metadata headers = call(HOST);
        assertTrue(!header(headers, "Approov-Token").isEmpty());
    }

    @Test
    public void theFirstInitializeRejectedBySdkPropagatesAndTheServiceIsNotEnabled() {
        // another caller initialized the SDK with a different account
        Approov.initialize(context, OTHER_CONFIG, "auto", null);
        configureEverything();

        assertThrows(IllegalStateException.class, () -> ApproovService.initialize(context, CONFIG));

        assertFalse(ApproovService.isApproovServiceEnabled());
        assertFalse(ApproovService.isApproovProtectionEnabled());
        // the configuration made before the failed call is not reset
        assertConfiguredEverything();
    }

    @Test
    public void aBadConfigPropagatesIllegalArgumentAndTheServiceIsNotEnabled() {
        configureEverything();

        assertThrows(IllegalArgumentException.class, () -> ApproovService.initialize(context, "corrupted-config"));

        assertFalse(ApproovService.isApproovServiceEnabled());
        assertFalse(ApproovService.isApproovProtectionEnabled());
        assertConfiguredEverything();
        assertEquals(Collections.singletonList("initialize"), sdk.snapshot());
    }

    @Test
    public void aValidConfigAfterBypassRejectedBySdkStaysInBypassAndPropagates() {
        Approov.initialize(context, OTHER_CONFIG, "auto", null);
        ApproovService.initialize(context, "");
        configureEverything();

        assertThrows(IllegalStateException.class, () -> ApproovService.initialize(context, CONFIG));

        assertTrue(ApproovService.isApproovServiceEnabled());
        assertFalse(ApproovService.isApproovProtectionEnabled());
        assertConfiguredEverything();
    }

    // ---- empty config, bypass mode and the two flags ----

    @Test
    public void theFlagsAreFalseBeforeAnyInitialize() {
        assertFalse(ApproovService.isApproovServiceEnabled());
        assertFalse(ApproovService.isApproovProtectionEnabled());
        assertFalse(ApproovService.isInitialized());
        assertFalse(ApproovService.isApproovEnabled());
    }

    @Test
    public void anEmptyConfigFirstEnablesTheServiceOnlyAndNeverTouchesTheSdk() {
        ApproovService.initialize(context, "", "comment");

        assertTrue(ApproovService.isApproovServiceEnabled());
        assertTrue(ApproovService.isInitialized());
        assertFalse(ApproovService.isApproovProtectionEnabled());
        assertFalse(ApproovService.isApproovEnabled());
        assertEquals(Collections.<String>emptyList(), sdk.snapshot());
    }

    @Test
    public void anEmptyThenAValidConfigUpgradesToProtected() {
        ApproovService.initialize(context, "");

        ApproovService.initialize(context, CONFIG, "upgrade");

        assertTrue(ApproovService.isApproovServiceEnabled());
        assertTrue(ApproovService.isApproovProtectionEnabled());
        assertEquals(CONFIG, sdk.lastInitializeConfig);
        assertEquals("upgrade", sdk.lastInitializeComment);
        assertNoFetch();
    }

    @Test
    public void anEmptyConfigAfterAValidOneIsIgnoredAndNotForwarded() {
        ApproovService.initialize(context, CONFIG);
        configureEverything();
        sdk.calls.clear();

        ApproovService.initialize(context, "", "anything");

        assertEquals("no SDK call at all", Collections.<String>emptyList(), sdk.snapshot());
        assertTrue(ApproovService.isApproovServiceEnabled());
        assertTrue(ApproovService.isApproovProtectionEnabled());
        assertConfiguredEverything();
    }

    @Test
    public void aCallBeforeTheFirstInitGoesOutUntouched() throws Exception {
        // spec 5.7(f): no Approov processing, no exception, no SDK call
        Metadata headers = new Metadata();
        headers.put(Metadata.Key.of("x-app", Metadata.ASCII_STRING_MARSHALLER), "app-value");
        headers.put(Metadata.Key.of("api-key", Metadata.ASCII_STRING_MARSHALLER), "api-key-placeholder");
        ApproovService.addApproov(HOST, 443, PATH, headers, true);
        assertEquals(new java.util.HashSet<>(java.util.Arrays.asList("x-app", "api-key")), headers.keys());
        assertEquals("app-value", headers.get(Metadata.Key.of("x-app", Metadata.ASCII_STRING_MARSHALLER)));
        assertEquals("api-key-placeholder", headers.get(Metadata.Key.of("api-key", Metadata.ASCII_STRING_MARSHALLER)));
        assertEquals(Collections.<String>emptyList(), sdk.snapshot());
    }

    @Test
    public void bypassModeSendsCallsUnchangedWithNoSdkCall() throws Exception {
        ApproovService.initialize(context, "");
        ApproovService.addSubstitutionHeader("api-key", null);

        Metadata headers = new Metadata();
        headers.put(key("api-key"), "the-key");
        headers.put(key("x-app"), "1");
        ApproovService.addApproov(HOST, PATH, headers);

        assertEquals(new java.util.HashSet<>(java.util.Arrays.asList("api-key", "x-app")), headers.keys());
        assertEquals("the-key", header(headers, "api-key"));
        assertEquals(Collections.<String>emptyList(), sdk.snapshot());
    }

    @Test
    public void bypassModeIgnoresARejectingMutator() throws Exception {
        ApproovService.initialize(context, "");
        ApproovService.setServiceMutator(new ApproovServiceMutator() {
            @Override
            public boolean handleInterceptorShouldProcessRequest(ApproovRequest request) throws ApproovException {
                throw new ApproovException("must not be called in bypass mode");
            }
        });

        assertTrue(call(HOST).keys().isEmpty());
    }
}
