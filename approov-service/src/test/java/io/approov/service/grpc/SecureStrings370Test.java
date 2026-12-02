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
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.util.Log;

import com.criticalblue.approovsdk.Approov;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLog;

import java.util.ArrayList;
import java.util.List;

import io.grpc.Metadata;

/**
 * The secure strings of a call. A secure string is substituted on a token-protected API (token
 * status SUCCESS) and on a secrets-only API (UNPROTECTED_URL), and never on another token status.
 * A secure string fetch that fails and lets the call proceed writes its status name in place of
 * the placeholder after any required prefix, for both standard mutators. UNKNOWN_KEY is the
 * exception, as the value is not a secure string key, so it is left as the app wrote it.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class SecureStrings370Test extends RequestPathTestBase {
    private static final String PLACEHOLDER = "api-key-placeholder";
    private static final String SECRET = "real-api-key-value";
    private static final String[] FAILURES = {"REJECTED", "DISABLED", "NO_NETWORK", "POOR_NETWORK",
            "NO_APPROOV_SERVICE", "INTERNAL_ERROR"};
    private static final ApproovServiceMutator[] STANDARD = {ApproovServiceMutator.CLOSE_FAILURE,
            ApproovServiceMutator.ALWAYS_PROCEED};

    private StatusSdk status;

    private void start(String prefix) {
        startProtected(PLACEHOLDER, SECRET);
        status = useStatusSdk();
        ApproovService.addSubstitutionHeader("x-api-key", prefix);
    }

    private static Metadata keyed(String value) {
        Metadata metadata = new Metadata();
        metadata.put(key("x-api-key"), value);
        return metadata;
    }

    private static List<String> all(Metadata metadata, String name) {
        List<String> values = new ArrayList<>();
        Iterable<String> found = metadata.getAll(key(name));
        if (found != null) {
            for (String value : found)
                values.add(value);
        }
        return values;
    }

    // ---- token-protected API ----

    @Test
    public void successSubstitutesTheSecureString() throws Exception {
        for (ApproovServiceMutator mutator : STANDARD) {
            start(null);
            ApproovService.setServiceMutator(mutator);
            Metadata headers = keyed(PLACEHOLDER);
            ApproovService.addApproov(HOST, PATH, headers);
            assertEquals(String.valueOf(mutator), SECRET, header(headers, "x-api-key"));
            assertNotEquals(String.valueOf(mutator), "", header(headers, "Approov-Token"));
        }
    }

    @Test
    public void aRequiredPrefixIsKeptOnSubstitution() throws Exception {
        start("Bearer ");
        Metadata headers = keyed("Bearer " + PLACEHOLDER);
        ApproovService.addApproov(HOST, PATH, headers);
        assertEquals("Bearer " + SECRET, header(headers, "x-api-key"));
    }

    @Test
    public void aSubstitutedHeaderIsSingleValued() throws Exception {
        start(null);
        Metadata headers = keyed("old-value");
        headers.put(key("x-api-key"), PLACEHOLDER);
        ApproovService.addApproov(HOST, PATH, headers);
        assertEquals(java.util.Collections.singletonList(SECRET), all(headers, "x-api-key"));
    }

    @Test
    public void aFailedSecureStringFetchWritesItsStatusInPlaceOfThePlaceholder() throws Exception {
        for (ApproovServiceMutator mutator : STANDARD) {
            for (String name : FAILURES) {
                start(null);
                ApproovService.setServiceMutator(mutator);
                status.secureStatus = Approov.TokenFetchStatus.valueOf(name);
                Metadata headers = keyed(PLACEHOLDER);
                ApproovService.addApproov(HOST, PATH, headers);
                String what = mutator + " " + name;
                assertEquals(what, name, header(headers, "x-api-key"));
                // the token header reports the token fetch, not the secure string
                String token = header(headers, "Approov-Token");
                assertFalse(what, token.isEmpty());
                assertNotEquals(what, name, token);
            }
        }
    }

    @Test
    public void theStatusIsWrittenAfterTheRequiredPrefix() throws Exception {
        start("Bearer ");
        status.secureStatus = Approov.TokenFetchStatus.REJECTED;
        Metadata headers = keyed("Bearer " + PLACEHOLDER);
        ApproovService.addApproov(HOST, PATH, headers);
        assertEquals("Bearer REJECTED", header(headers, "x-api-key"));
    }

    @Test
    public void unknownKeyLeavesTheValueAsTheAppWroteIt() throws Exception {
        for (ApproovServiceMutator mutator : STANDARD) {
            start(null);
            ApproovService.setServiceMutator(mutator);
            status.secureStatus = Approov.TokenFetchStatus.UNKNOWN_KEY;
            Metadata headers = keyed(PLACEHOLDER);
            ApproovService.addApproov(HOST, PATH, headers);
            assertEquals(String.valueOf(mutator), PLACEHOLDER, header(headers, "x-api-key"));
        }
    }

    @Test
    public void aValueThatIsNotAKeyIsLeftUntouchedByTheMiniSdk() throws Exception {
        start(null);
        Metadata headers = keyed("not-a-key");
        ApproovService.addApproov(HOST, PATH, headers);
        assertEquals("not-a-key", header(headers, "x-api-key"));
    }

    @Test
    public void aHeaderWithoutTheRequiredPrefixOrWithOnlyThePrefixIsNotFetched() throws Exception {
        start("Bearer ");
        Metadata noPrefix = keyed(PLACEHOLDER);
        ApproovService.addApproov(HOST, PATH, noPrefix);
        assertEquals(PLACEHOLDER, header(noPrefix, "x-api-key"));
        Metadata onlyPrefix = keyed("Bearer ");
        ApproovService.addApproov(HOST, PATH, onlyPrefix);
        assertEquals("Bearer ", header(onlyPrefix, "x-api-key"));
        assertEquals(0, sdk.count("fetchSecureStringAndWait"));
    }

    @Test
    public void aHeaderThatIsNotOnTheCallIsNotFetched() throws Exception {
        start(null);
        ApproovService.addApproov(HOST, PATH, new Metadata());
        assertEquals(0, sdk.count("fetchSecureStringAndWait"));
    }

    @Test
    public void aRemovedSubstitutionHeaderIsLeftAlone() throws Exception {
        start(null);
        ApproovService.removeSubstitutionHeader("x-api-key");
        Metadata headers = keyed(PLACEHOLDER);
        ApproovService.addApproov(HOST, PATH, headers);
        assertEquals(PLACEHOLDER, header(headers, "x-api-key"));
    }

    // ---- secrets-only API ----

    @Test
    public void unprotectedUrlSubstitutesTheSecureStringWithoutAnyApproovHeader() throws Exception {
        for (ApproovServiceMutator mutator : STANDARD) {
            start(null);
            ApproovService.setServiceMutator(mutator);
            status.tokenStatus = Approov.TokenFetchStatus.UNPROTECTED_URL;
            Metadata headers = keyed(PLACEHOLDER);
            ApproovService.addApproov(HOST, PATH, headers);
            assertEquals(String.valueOf(mutator), SECRET, header(headers, "x-api-key"));
            assertNull(String.valueOf(mutator), header(headers, "Approov-Token"));
            assertNull(String.valueOf(mutator), header(headers, "Approov-TraceID"));
        }
    }

    @Test
    public void aSecretsOnlyCallGetsTheStatusOfAFailedSecureStringFetch() throws Exception {
        for (ApproovServiceMutator mutator : STANDARD) {
            start(null);
            ApproovService.setServiceMutator(mutator);
            status.tokenStatus = Approov.TokenFetchStatus.UNPROTECTED_URL;
            status.secureStatus = Approov.TokenFetchStatus.REJECTED;
            Metadata headers = keyed(PLACEHOLDER);
            ApproovService.addApproov(HOST, PATH, headers);
            assertEquals(String.valueOf(mutator), "REJECTED", header(headers, "x-api-key"));
            assertNull(String.valueOf(mutator), header(headers, "Approov-Token"));
        }
    }

    // ---- no secure string on any other token status ----

    @Test
    public void aFailedTokenFetchLeavesThePlaceholderAndFetchesNoSecureString() throws Exception {
        for (String name : new String[] {"REJECTED", "NO_NETWORK", "NO_APPROOV_SERVICE", "DISABLED"}) {
            start(null);
            ApproovService.setServiceMutator(ApproovServiceMutator.ALWAYS_PROCEED);
            status.tokenStatus = Approov.TokenFetchStatus.valueOf(name);
            Metadata headers = keyed(PLACEHOLDER);
            ApproovService.addApproov(HOST, PATH, headers);
            assertEquals(name, PLACEHOLDER, header(headers, "x-api-key"));
            assertEquals(name, "", header(headers, "Approov-Token"));
            assertEquals(name, 0, sdk.count("fetchSecureStringAndWait"));
        }
    }

    @Test
    public void aBadUrlCallOverTlsLeavesThePlaceholderWithNoApproovHeader() throws Exception {
        start(null);
        ApproovService.setServiceMutator(ApproovServiceMutator.ALWAYS_PROCEED);
        status.tokenStatus = Approov.TokenFetchStatus.BAD_URL;
        Metadata headers = keyed(PLACEHOLDER);
        ShadowLog.reset();
        ApproovService.addApproov(HOST, PATH, headers);
        assertEquals(PLACEHOLDER, header(headers, "x-api-key"));
        assertNull(header(headers, "Approov-Token"));
        assertEquals(0, sdk.count("fetchSecureStringAndWait"));

        // the placeholder left is named in a warning
        boolean named = false;
        for (ShadowLog.LogItem item : ShadowLog.getLogs()) {
            if ((item.type == Log.WARN) && item.msg.contains("Secure string not substituted in header x-api-key"))
                named = true;
        }
        assertTrue("a warning names the header", named);
    }

    @Test
    public void unknownUrlLeavesThePlaceholderAndFetchesNoSecureString() throws Exception {
        for (ApproovServiceMutator mutator : STANDARD) {
            start(null);
            ApproovService.setServiceMutator(mutator);
            status.tokenStatus = Approov.TokenFetchStatus.UNKNOWN_URL;
            Metadata headers = keyed(PLACEHOLDER);
            ApproovService.addApproov(HOST, PATH, headers);
            assertEquals(String.valueOf(mutator), PLACEHOLDER, header(headers, "x-api-key"));
            assertNull(String.valueOf(mutator), header(headers, "Approov-Token"));
            assertEquals(String.valueOf(mutator), 0, sdk.count("fetchSecureStringAndWait"));
        }
    }

    @Test
    public void closeFailureAbortsBeforeAnySecureStringIsFetched() {
        start(null);
        status.tokenStatus = Approov.TokenFetchStatus.REJECTED;
        Metadata headers = keyed(PLACEHOLDER);
        try {
            ApproovService.addApproov(HOST, PATH, headers);
            fail("the call must be aborted");
        } catch (ApproovException e) {
            assertSame(ApproovFetchStatusException.class, e.getClass());
        }
        assertEquals(PLACEHOLDER, header(headers, "x-api-key"));
        assertEquals(0, sdk.count("fetchSecureStringAndWait"));
    }

    // ---- custom mutators ----

    // a mutator whose substitution hook answers the given decision
    private static ApproovServiceMutator substitutionDecision(boolean decision) {
        return new ApproovServiceMutator() {
            @Override
            public boolean handleInterceptorHeaderSubstitutionResult(Approov.TokenFetchResult approovResults,
                    String header) {
                return decision;
            }
        };
    }

    @Test
    public void aCustomMutatorSkippingASuccessLeavesThePlaceholder() throws Exception {
        start(null);
        ApproovService.setServiceMutator(substitutionDecision(false));
        Metadata headers = keyed(PLACEHOLDER);
        ApproovService.addApproov(HOST, PATH, headers);
        assertEquals(PLACEHOLDER, header(headers, "x-api-key"));
    }

    @Test
    public void aCustomMutatorAnsweringTrueOnAFailureStillGetsTheStatus() throws Exception {
        for (boolean decision : new boolean[] {false, true}) {
            start(null);
            ApproovService.setServiceMutator(substitutionDecision(decision));
            status.secureStatus = Approov.TokenFetchStatus.REJECTED;
            Metadata headers = keyed(PLACEHOLDER);
            ApproovService.addApproov(HOST, PATH, headers);
            assertEquals("decision " + decision, "REJECTED", header(headers, "x-api-key"));
        }
    }

    @Test
    public void aCustomMutatorMayAbortOnAFailedSecureString() {
        ApproovException abort = new ApproovException("app policy: no secret, no call");
        start(null);
        ApproovService.setServiceMutator(new ApproovServiceMutator() {
            @Override
            public boolean handleInterceptorHeaderSubstitutionResult(Approov.TokenFetchResult approovResults,
                    String header) throws ApproovException {
                if (approovResults.getStatus() != Approov.TokenFetchStatus.SUCCESS)
                    throw abort;
                return true;
            }
        });
        status.secureStatus = Approov.TokenFetchStatus.REJECTED;
        try {
            ApproovService.addApproov(HOST, PATH, keyed(PLACEHOLDER));
            fail("the abort of the app must reach the caller");
        } catch (ApproovException e) {
            assertSame(abort, e);
        }
    }

    @Test
    public void aSubstitutedHeaderStaysSingleValuedWhenTheProcessedRequestHookAddsItAgain() throws Exception {
        start(null);
        ApproovService.setServiceMutator(new ApproovServiceMutator() {
            @Override
            public ApproovRequest handleInterceptorProcessedRequest(ApproovRequest request,
                    ApproovRequestMutations changes) {
                request.getHeaders().put(key("x-api-key"), PLACEHOLDER);
                return request;
            }
        });
        Metadata headers = keyed(PLACEHOLDER);
        ApproovService.addApproov(HOST, PATH, headers);
        assertEquals(java.util.Collections.singletonList(SECRET), all(headers, "x-api-key"));
        assertTrue(header(headers, "Approov-Token") != null);
    }
}
