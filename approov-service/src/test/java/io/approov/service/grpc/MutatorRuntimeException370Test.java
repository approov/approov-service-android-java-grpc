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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.util.Log;

import com.criticalblue.approovsdk.Approov;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLog;

import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;

import io.grpc.Metadata;

/**
 * A RuntimeException thrown by the service mutator of the app, or by the Approov SDK, never
 * leaves the request path as such. The layer converts it to an ApproovException with the original
 * as its cause, logs it at error level naming the hook, and the call fails. An ApproovException
 * thrown by a hook is how an app aborts a call, and it reaches the caller unchanged.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class MutatorRuntimeException370Test extends RequestPathTestBase {
    /** A mutator with the default decisions that throws from one chosen hook. */
    private static final class ThrowingMutator implements ApproovServiceMutator {
        final String hook;
        final Supplier<? extends Exception> failure;

        ThrowingMutator(String hook, Supplier<? extends Exception> failure) {
            this.hook = hook;
            this.failure = failure;
        }

        private void trip(String name) throws ApproovException {
            if (!name.equals(hook))
                return;
            Exception e = failure.get();
            if (e instanceof ApproovException)
                throw (ApproovException) e;
            if (e instanceof RuntimeException)
                throw (RuntimeException) e;
            throw new AssertionError("a hook cannot throw " + e);
        }

        @Override
        public boolean handleInterceptorShouldProcessRequest(ApproovRequest request) throws ApproovException {
            trip("handleInterceptorShouldProcessRequest");
            return ApproovServiceMutator.super.handleInterceptorShouldProcessRequest(request);
        }

        @Override
        public boolean handleInterceptorFetchTokenResult(Approov.TokenFetchResult approovResults, String url)
                throws ApproovException {
            trip("handleInterceptorFetchTokenResult");
            return ApproovServiceMutator.super.handleInterceptorFetchTokenResult(approovResults, url);
        }

        @Override
        public boolean handleInterceptorHeaderSubstitutionResult(Approov.TokenFetchResult approovResults,
                String header) throws ApproovException {
            trip("handleInterceptorHeaderSubstitutionResult");
            return ApproovServiceMutator.super.handleInterceptorHeaderSubstitutionResult(approovResults, header);
        }

        @Override
        public ApproovRequest handleInterceptorProcessedRequest(ApproovRequest request,
                ApproovRequestMutations changes) throws ApproovException {
            trip("handleInterceptorProcessedRequest");
            return ApproovServiceMutator.super.handleInterceptorProcessedRequest(request, changes);
        }

        @Override
        public String toString() {
            return "ThrowingMutator(" + hook + ")";
        }
    }

    private static final String[] HOOKS = {
        "handleInterceptorShouldProcessRequest",
        "handleInterceptorFetchTokenResult",
        "handleInterceptorHeaderSubstitutionResult",
        "handleInterceptorProcessedRequest",
    };

    private static final List<Supplier<RuntimeException>> FAILURES = Arrays.<Supplier<RuntimeException>>asList(
            () -> new NullPointerException("app null pointer"),
            () -> new IllegalStateException("app illegal state"));

    @Before
    public void startProtectedCalls() {
        startProtected("the-key", "the-secret");
        ApproovService.addSubstitutionHeader("x-api-key", null);
        ShadowLog.reset();
    }

    private static Metadata withKey() {
        Metadata metadata = new Metadata();
        metadata.put(key("x-api-key"), "the-key");
        return metadata;
    }

    private static boolean loggedErrorNaming(String text) {
        for (ShadowLog.LogItem item : ShadowLog.getLogs()) {
            if ((item.type == Log.ERROR) && (item.msg != null) && item.msg.contains(text))
                return true;
        }
        return false;
    }

    @Test
    public void aRuntimeExceptionFromEveryRequestPathHookIsAnApproovExceptionWithItsCause() {
        for (String hook : HOOKS) {
            for (Supplier<RuntimeException> failure : FAILURES) {
                RuntimeException[] thrown = new RuntimeException[1];
                ApproovService.setServiceMutator(new ThrowingMutator(hook, () -> {
                    thrown[0] = failure.get();
                    return thrown[0];
                }));
                ShadowLog.reset();
                try {
                    ApproovService.addApproov(HOST, PATH, withKey());
                    fail(hook + ": the call must fail");
                } catch (ApproovException e) {
                    assertSame(hook, ApproovException.class, e.getClass());
                    assertSame(hook + ": the original is the cause", thrown[0], e.getCause());
                    assertTrue(hook + ": " + e.getMessage(), e.getMessage().contains(hook));
                }
                assertTrue(hook + ": an error names the hook: " + ShadowLog.getLogs(), loggedErrorNaming(hook));
            }
        }
    }

    @Test
    public void aFailureBeforeTheTokenFetchSendsNothingAndFetchesNothing() {
        ApproovService.setServiceMutator(new ThrowingMutator("handleInterceptorShouldProcessRequest",
                () -> new IllegalStateException("boom")));
        Metadata headers = withKey();
        try {
            ApproovService.addApproov(HOST, PATH, headers);
            fail("the call must fail");
        } catch (ApproovException expected) {
            // no fetch was made
        }
        assertNull(header(headers, "Approov-Token"));
        assertEquals("the-key", header(headers, "x-api-key"));
        assertEquals(0, sdk.count("fetchApproovTokenAndWait"));
    }

    @Test
    public void anApproovExceptionFromAHookReachesTheCallerUnchanged() {
        for (String hook : HOOKS) {
            ApproovException abort = new ApproovException("app policy: abort in " + hook);
            ApproovService.setServiceMutator(new ThrowingMutator(hook, () -> abort));
            try {
                ApproovService.addApproov(HOST, PATH, withKey());
                fail(hook + ": the call must be aborted");
            } catch (ApproovException e) {
                assertSame(hook, abort, e);
            }
        }
    }

    @Test
    public void aFailedHookDoesNotPoisonTheNextCall() throws Exception {
        ApproovService.setServiceMutator(new ThrowingMutator("handleInterceptorFetchTokenResult",
                () -> new IllegalStateException("boom")));
        try {
            call(HOST);
            fail("the call must fail");
        } catch (ApproovException expected) {
            // the next call uses the standard decisions again
        }
        ApproovService.setServiceMutator(null);
        Metadata headers = withKey();
        ApproovService.addApproov(HOST, PATH, headers);
        assertEquals("the-secret", header(headers, "x-api-key"));
        assertTrue(!header(headers, "Approov-Token").isEmpty());
    }

    @Test
    public void aStandardDecisionIsNotReportedAsAFailureOfAHook() {
        StatusSdk status = useStatusSdk();
        status.tokenStatus = Approov.TokenFetchStatus.REJECTED;
        try {
            call(HOST);
            fail("CLOSE_FAILURE must abort the call");
        } catch (ApproovException e) {
            assertSame(ApproovFetchStatusException.class, e.getClass());
            assertNull(e.getCause());
        }
    }

    // ---- the SDK ----

    @Test
    public void aRuntimeExceptionFromTheTokenFetchIsAnApproovExceptionWithItsCause() {
        IllegalStateException sdkFailure = new IllegalStateException("sdk down in test");
        RecordingSdk.install(new RecordingSdk() {
            @Override
            public Approov.TokenFetchResult fetchApproovTokenAndWait(String url) {
                throw sdkFailure;
            }
        });
        ShadowLog.reset();
        try {
            call(HOST);
            fail("the call must fail");
        } catch (ApproovException e) {
            assertSame(sdkFailure, e.getCause());
        }
        assertTrue(loggedErrorNaming("fetchApproovTokenAndWait"));
    }

    @Test
    public void aMissingTokenFetchResultIsAnApproovException() {
        RecordingSdk.install(new RecordingSdk() {
            @Override
            public Approov.TokenFetchResult fetchApproovTokenAndWait(String url) {
                return null;
            }
        });
        try {
            call(HOST);
            fail("the call must fail");
        } catch (ApproovException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("no result"));
        }
    }

    @Test
    public void aRuntimeExceptionFromTheBindingValueIsAnApproovExceptionWithItsCause() {
        IllegalArgumentException sdkFailure = new IllegalArgumentException("binding rejected in test");
        RecordingSdk.install(new RecordingSdk() {
            @Override
            public void setDataHashInToken(String data) {
                throw sdkFailure;
            }
        });
        ApproovService.setBindingHeader("authorization");
        Metadata headers = new Metadata();
        headers.put(key("authorization"), "Bearer token");
        try {
            ApproovService.addApproov(HOST, PATH, headers);
            fail("the call must fail");
        } catch (ApproovException e) {
            assertSame(sdkFailure, e.getCause());
        }
        assertNull(header(headers, "Approov-Token"));
    }

    @Test
    public void aRuntimeExceptionFromASecureStringFetchIsAnApproovExceptionWithItsCause() {
        IllegalStateException sdkFailure = new IllegalStateException("secure string failure in test");
        RecordingSdk.install(new RecordingSdk() {
            @Override
            public Approov.TokenFetchResult fetchSecureStringAndWait(String key, String newDefinition) {
                throw sdkFailure;
            }
        });
        try {
            ApproovService.addApproov(HOST, PATH, withKey());
            fail("the call must fail");
        } catch (ApproovException e) {
            assertSame(sdkFailure, e.getCause());
        }
    }
}
