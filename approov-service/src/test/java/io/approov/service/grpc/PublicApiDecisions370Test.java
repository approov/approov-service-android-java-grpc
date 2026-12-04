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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.util.Log;

import com.criticalblue.approovsdk.Approov;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLog;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;

/**
 * The public API decisions that are the same on every Approov package: DEFAULT is declared as the
 * interface and is CLOSE_FAILURE in this release, an invalid exclusion regular expression is
 * logged as an error and adds nothing without an exception, the status of a failure is on the
 * exceptions of the layer, and the direct methods fail until Approov protection is enabled.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
@SuppressWarnings("deprecation")
public class PublicApiDecisions370Test extends RequestPathTestBase {
    // true if the layer logged an error naming the regular expression
    private static boolean loggedErrorFor(String regex) {
        for (ShadowLog.LogItem item : ShadowLog.getLogs()) {
            if ((item.type == Log.ERROR) && item.msg.contains("addExclusionURLRegex " + regex))
                return true;
        }
        return false;
    }

    // ---- mutator constants ----

    @Test
    public void defaultIsDeclaredAsTheInterfaceAndIsCloseFailure() throws Exception {
        Field field = ApproovServiceMutator.class.getField("DEFAULT");
        assertSame("DEFAULT is typed as the interface, not as the class it points at",
                ApproovServiceMutator.class, field.getType());
        assertTrue(Modifier.isStatic(field.getModifiers()) && Modifier.isFinal(field.getModifiers()));
        assertSame(ApproovServiceMutator.CLOSE_FAILURE, ApproovServiceMutator.DEFAULT);
        assertSame(ApproovServiceMutator.class, ApproovServiceMutator.class.getField("CLOSE_FAILURE").getType());
        assertSame(ApproovServiceMutator.class, ApproovServiceMutator.class.getField("ALWAYS_PROCEED").getType());
        assertSame("the out-of-the-box mutator", ApproovServiceMutator.DEFAULT, ApproovService.getServiceMutator());
    }

    @Test
    public void setServiceMutatorWithNullRestoresTheDefault() {
        ApproovService.setServiceMutator(ApproovServiceMutator.ALWAYS_PROCEED);
        assertSame(ApproovServiceMutator.ALWAYS_PROCEED, ApproovService.getServiceMutator());
        ApproovService.setServiceMutator(null);
        assertSame(ApproovServiceMutator.DEFAULT, ApproovService.getServiceMutator());
    }

    @Test
    public void onlyTheNetworkStatusesAreNetworkFailures() {
        for (Approov.TokenFetchStatus status : Approov.TokenFetchStatus.values()) {
            boolean expected = (status == Approov.TokenFetchStatus.NO_NETWORK)
                    || (status == Approov.TokenFetchStatus.POOR_NETWORK)
                    || (status == Approov.TokenFetchStatus.MITM_DETECTED);
            assertEquals(status.name(), expected, ApproovServiceMutator.isNetworkFailure(status));
        }
    }

    // ---- the exceptions ----

    @Test
    public void theExceptionsFormOneFamilyThatCarriesTheStatus() {
        ApproovNetworkException network = new ApproovNetworkException(Approov.TokenFetchStatus.NO_NETWORK, "m");
        assertTrue(network instanceof ApproovFetchStatusException);
        assertTrue(network instanceof ApproovException);
        assertSame(Approov.TokenFetchStatus.NO_NETWORK, network.getTokenFetchStatus());
        assertNull(new ApproovNetworkException("m").getTokenFetchStatus());

        ApproovRejectionException rejection = new ApproovRejectionException("m", "ARC-1", "reason-a,reason-b");
        assertTrue(rejection instanceof ApproovFetchStatusException);
        assertSame(Approov.TokenFetchStatus.REJECTED, rejection.getTokenFetchStatus());
        assertEquals("ARC-1", rejection.getARC());
        assertEquals("reason-a,reason-b", rejection.getRejectionReasons());

        ApproovFetchStatusException other = new ApproovFetchStatusException(Approov.TokenFetchStatus.DISABLED, "m");
        assertSame(Approov.TokenFetchStatus.DISABLED, other.getTokenFetchStatus());
        assertEquals("m", other.getMessage());
    }

    @Test
    public void theDirectDecisionsThrowTheSameFamily() {
        ApproovServiceMutator mutator = ApproovServiceMutator.CLOSE_FAILURE;
        ApproovFetchStatusException network = assertThrows(ApproovFetchStatusException.class,
                () -> mutator.handleFetchTokenResult(result(Approov.TokenFetchStatus.POOR_NETWORK)));
        assertSame(ApproovNetworkException.class, network.getClass());
        ApproovFetchStatusException rejected = assertThrows(ApproovFetchStatusException.class,
                () -> mutator.handleFetchSecureStringResult(
                        result(Approov.TokenFetchStatus.REJECTED, "", "ARC-9"), "lookup", "the-key"));
        assertSame(ApproovRejectionException.class, rejected.getClass());
        assertEquals("ARC-9", ((ApproovRejectionException) rejected).getARC());
        ApproovFetchStatusException other = assertThrows(ApproovFetchStatusException.class,
                () -> mutator.handleFetchCustomJWTResult(result(Approov.TokenFetchStatus.DISABLED)));
        assertSame(ApproovFetchStatusException.class, other.getClass());
        assertSame(Approov.TokenFetchStatus.DISABLED, other.getTokenFetchStatus());
    }

    @Test
    public void aSecureStringLookupOfAnUnknownKeyIsNotAFailureButAJwtIsNot() throws Exception {
        ApproovServiceMutator.CLOSE_FAILURE.handleFetchSecureStringResult(
                result(Approov.TokenFetchStatus.UNKNOWN_KEY), "lookup", "missing-key");
        ApproovServiceMutator.CLOSE_FAILURE.handlePrecheckResult(result(Approov.TokenFetchStatus.UNKNOWN_KEY));
        assertThrows(ApproovFetchStatusException.class, () -> ApproovServiceMutator.CLOSE_FAILURE
                .handleFetchCustomJWTResult(result(Approov.TokenFetchStatus.UNKNOWN_KEY)));
    }

    // ---- exclusion regular expressions ----

    @Test
    public void anInvalidExclusionRegexIsLoggedAsAnErrorAndAddsNothing() {
        ShadowLog.reset();
        ApproovService.addExclusionURLRegex("(");
        assertTrue("an error names the pattern: " + ShadowLog.getLogs(), loggedErrorFor("("));
        assertEquals(Collections.emptyMap(), ApproovService.getExclusionURLRegexs());
    }

    @Test
    public void anInvalidExclusionRegexLeavesTheValidOnesInPlace() {
        ShadowLog.reset();
        ApproovService.addExclusionURLRegex("^https://health\\.example\\.com/");
        ApproovService.addExclusionURLRegex("[unclosed");
        assertTrue(loggedErrorFor("[unclosed"));
        assertEquals(Collections.singleton("^https://health\\.example\\.com/"),
                ApproovService.getExclusionURLRegexs().keySet());
        assertTrue(ApproovService.getExclusionURLRegexs().get("^https://health\\.example\\.com/")
                .matcher("https://health.example.com/ping").find());
    }

    @Test
    public void aNullExclusionRegexIsIgnored() {
        ApproovService.addExclusionURLRegex(null);
        ApproovService.removeExclusionURLRegex(null);
        assertTrue(ApproovService.getExclusionURLRegexs().isEmpty());
    }

    @Test
    public void addExclusionURLRegexDeclaresNoCheckedException() throws Exception {
        Method method = ApproovService.class.getMethod("addExclusionURLRegex", String.class);
        assertEquals("no checked exception, so 3.5.x callers still compile", 0, method.getExceptionTypes().length);
    }

    // ---- direct methods before protection ----

    private interface DirectCall {
        void call() throws ApproovException;
    }

    private static void assertAllFail(String when) {
        DirectCall[] calls = {
            () -> ApproovService.fetchToken("https://" + HOST + "/v1"),
            () -> ApproovService.fetchSecureString("the-key", null),
            () -> ApproovService.fetchCustomJWT("{}"),
            ApproovService::precheck,
            ApproovService::getDeviceID,
            () -> ApproovService.setDevKey("dev-key"),
            () -> ApproovService.setDataHashInToken("data"),
        };
        for (int i = 0; i < calls.length; i++) {
            final int index = i;
            ApproovException e = assertThrows(when + ": call " + index, ApproovException.class, calls[index]::call);
            assertTrue(when + ": " + e.getMessage(), e.getMessage().contains("not initialized"));
        }
    }

    @Test
    public void theDirectMethodsFailBeforeTheFirstInit() {
        assertAllFail("before initialize");
        assertEquals(java.util.Collections.<String>emptyList(), sdk.snapshot());
    }

    @Test
    public void theDirectMethodsFailInBypassMode() {
        ApproovService.initialize(context, "");
        assertAllFail("bypass");
        assertEquals(java.util.Collections.<String>emptyList(), sdk.snapshot());
    }

    @Test
    public void theMessageSignaturesAreNullWithoutProtection() {
        assertNull(ApproovService.getAccountMessageSignature("message"));
        assertNull(ApproovService.getInstallMessageSignature("message"));
        ApproovService.initialize(context, "");
        assertNull(ApproovService.getAccountMessageSignature("message"));
        assertNull(ApproovService.getInstallMessageSignature("message"));
        assertNotNull(ApproovService.getServiceMutator());
        assertFalse(ApproovService.isApproovProtectionEnabled());
    }
}
