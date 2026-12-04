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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.criticalblue.approovsdk.Approov;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import io.grpc.Metadata;

/**
 * The decisions of the two standard mutators on the request path, which are tested through
 * ApproovService.addApproov. CLOSE_FAILURE, which is the default, aborts a call on a token fetch
 * failure other than NO_APPROOV_SERVICE. ALWAYS_PROCEED never aborts a call. Under both, SUCCESS
 * sends the token, NO_APPROOV_SERVICE sends an empty token header, and UNKNOWN_URL and
 * UNPROTECTED_URL send no Approov header. The token header holds the status name instead of an
 * empty token when setUseApproovStatusIfNoToken is set. The host of the calls is an Approov API
 * domain, so a failure status is a decision for the mutator.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
@SuppressWarnings("deprecation")
public class StandardMutatorDecisions370Test extends RequestPathTestBase {
    private static final String TOKEN = "token-from-the-sdk";
    private static final String[] NETWORK_FAILURES = {"NO_NETWORK", "POOR_NETWORK", "MITM_DETECTED"};
    private static final String[] OTHER_FAILURES = {"REJECTED", "DISABLED", "INTERNAL_ERROR", "BAD_URL"};

    private StatusSdk status;

    private void start(ApproovServiceMutator mutator, Approov.TokenFetchStatus tokenStatus) {
        startProtected();
        status = useStatusSdk();
        status.tokenStatus = tokenStatus;
        // the SDK only gives a token with SUCCESS
        status.tokenValue = (tokenStatus == Approov.TokenFetchStatus.SUCCESS) ? TOKEN : "";
        ApproovService.setServiceMutator(mutator);
    }

    private static Approov.TokenFetchStatus status(String name) {
        return Approov.TokenFetchStatus.valueOf(name);
    }

    private static void assertNoApproovHeaders(String what, Metadata headers) {
        assertNull(what + ": token", header(headers, "Approov-Token"));
        assertNull(what + ": trace ID", header(headers, "Approov-TraceID"));
    }

    // asserts that a call is aborted with exactly the given exception class and the status on it
    private void assertAborts(String what, Class<? extends ApproovFetchStatusException> expected, String statusName) {
        Metadata headers = new Metadata();
        try {
            ApproovService.addApproov(HOST, PATH, headers);
            fail(what + ": the call must be aborted");
        } catch (ApproovException e) {
            assertEquals(what, expected, e.getClass());
            assertSame(what, status(statusName), ((ApproovFetchStatusException) e).getTokenFetchStatus());
        }
        assertTrue(what + ": the metadata is unchanged", headers.keys().isEmpty());
    }

    // ---- CLOSE_FAILURE ----

    @Test
    public void closeFailureSendsTheTokenOnSuccess() throws Exception {
        start(ApproovServiceMutator.CLOSE_FAILURE, Approov.TokenFetchStatus.SUCCESS);
        assertEquals(TOKEN, header(call(HOST), "Approov-Token"));
    }

    @Test
    public void closeFailureSendsAnEmptyTokenHeaderOnNoApproovService() throws Exception {
        start(ApproovServiceMutator.CLOSE_FAILURE, Approov.TokenFetchStatus.NO_APPROOV_SERVICE);
        assertEquals("", header(call(HOST), "Approov-Token"));
    }

    @Test
    public void closeFailureSendsNoHeaderOnUnknownUrlAndUnprotectedUrl() throws Exception {
        for (Approov.TokenFetchStatus tokenStatus : new Approov.TokenFetchStatus[] {
                Approov.TokenFetchStatus.UNKNOWN_URL, Approov.TokenFetchStatus.UNPROTECTED_URL}) {
            start(ApproovServiceMutator.CLOSE_FAILURE, tokenStatus);
            assertNoApproovHeaders(tokenStatus.name(), call(HOST));
        }
    }

    @Test
    public void closeFailureAbortsOnANetworkFailureWithTheNetworkException() {
        for (String name : NETWORK_FAILURES) {
            start(ApproovServiceMutator.CLOSE_FAILURE, status(name));
            assertAborts("CLOSE_FAILURE " + name, ApproovNetworkException.class, name);
        }
    }

    @Test
    public void closeFailureAbortsOnEveryOtherFailureWithTheStatusException() {
        for (String name : OTHER_FAILURES) {
            start(ApproovServiceMutator.CLOSE_FAILURE, status(name));
            assertAborts("CLOSE_FAILURE " + name, ApproovFetchStatusException.class, name);
        }
    }

    @Test
    public void theMessageOfAnAbortNamesTheHostAndTheStatus() {
        start(ApproovServiceMutator.CLOSE_FAILURE, Approov.TokenFetchStatus.REJECTED);
        try {
            call(HOST);
            fail("the call must be aborted");
        } catch (ApproovException e) {
            assertTrue(e.getMessage(), e.getMessage().contains(HOST));
            assertTrue(e.getMessage(), e.getMessage().contains("REJECTED"));
        }
    }

    @Test
    public void theDefaultMutatorIsCloseFailure() {
        start(ApproovServiceMutator.CLOSE_FAILURE, Approov.TokenFetchStatus.REJECTED);
        ApproovService.setServiceMutator(null);
        assertSame(ApproovServiceMutator.DEFAULT, ApproovService.getServiceMutator());
        assertSame(ApproovServiceMutator.CLOSE_FAILURE, ApproovService.getServiceMutator());
        assertAborts("default", ApproovFetchStatusException.class, "REJECTED");
    }

    // ---- ALWAYS_PROCEED ----

    @Test
    public void alwaysProceedSendsTheTokenOnSuccess() throws Exception {
        start(ApproovServiceMutator.ALWAYS_PROCEED, Approov.TokenFetchStatus.SUCCESS);
        assertEquals(TOKEN, header(call(HOST), "Approov-Token"));
    }

    @Test
    public void alwaysProceedSendsAnEmptyTokenHeaderOnEveryFailure() throws Exception {
        for (String name : new String[] {"NO_APPROOV_SERVICE", "NO_NETWORK", "POOR_NETWORK", "MITM_DETECTED",
                "REJECTED", "DISABLED", "INTERNAL_ERROR"}) {
            start(ApproovServiceMutator.ALWAYS_PROCEED, status(name));
            Metadata headers = call(HOST);
            assertEquals("ALWAYS_PROCEED " + name, "", header(headers, "Approov-Token"));
        }
    }

    @Test
    public void alwaysProceedSendsABadUrlCallOverTlsWithNoApproovHeader() throws Exception {
        // the SDK cannot use the URL, so the call goes out as the app wrote it, as a call without TLS does
        start(ApproovServiceMutator.ALWAYS_PROCEED, Approov.TokenFetchStatus.BAD_URL);
        assertNoApproovHeaders("ALWAYS_PROCEED BAD_URL", call(HOST));
        ApproovService.setUseApproovStatusIfNoToken(true);
        assertNoApproovHeaders("ALWAYS_PROCEED BAD_URL with the status option", call(HOST));
    }

    @Test
    public void alwaysProceedSendsNoHeaderOnUnknownUrlAndUnprotectedUrl() throws Exception {
        for (Approov.TokenFetchStatus tokenStatus : new Approov.TokenFetchStatus[] {
                Approov.TokenFetchStatus.UNKNOWN_URL, Approov.TokenFetchStatus.UNPROTECTED_URL}) {
            start(ApproovServiceMutator.ALWAYS_PROCEED, tokenStatus);
            assertNoApproovHeaders(tokenStatus.name(), call(HOST));
        }
    }

    // ---- the status in the token header ----

    @Test
    public void theStatusNameReplacesAnEmptyTokenWhenTheOptionIsSet() throws Exception {
        for (ApproovServiceMutator mutator : new ApproovServiceMutator[] {ApproovServiceMutator.CLOSE_FAILURE,
                ApproovServiceMutator.ALWAYS_PROCEED}) {
            start(mutator, Approov.TokenFetchStatus.NO_APPROOV_SERVICE);
            ApproovService.setUseApproovStatusIfNoToken(true);
            assertEquals(mutator + " NO_APPROOV_SERVICE", "NO_APPROOV_SERVICE",
                    header(call(HOST), "Approov-Token"));
        }
    }

    @Test
    public void alwaysProceedWritesEveryFailureStatusInTheTokenHeader() throws Exception {
        for (String name : new String[] {"NO_APPROOV_SERVICE", "NO_NETWORK", "POOR_NETWORK", "MITM_DETECTED",
                "REJECTED", "DISABLED", "INTERNAL_ERROR"}) {
            start(ApproovServiceMutator.ALWAYS_PROCEED, status(name));
            ApproovService.setUseApproovStatusIfNoToken(true);
            assertEquals(name, name, header(call(HOST), "Approov-Token"));
        }
    }

    @Test
    public void closeFailureLetsANetworkFailureProceedWithItsStatusWhenTheOptionIsSet() throws Exception {
        for (String name : NETWORK_FAILURES) {
            start(ApproovServiceMutator.CLOSE_FAILURE, status(name));
            ApproovService.setUseApproovStatusIfNoToken(true);
            assertEquals(name, name, header(call(HOST), "Approov-Token"));
        }
    }

    @Test
    public void closeFailureStillAbortsOnOtherFailuresWhenTheOptionIsSet() {
        for (String name : OTHER_FAILURES) {
            start(ApproovServiceMutator.CLOSE_FAILURE, status(name));
            ApproovService.setUseApproovStatusIfNoToken(true);
            assertAborts("CLOSE_FAILURE with the option " + name, ApproovFetchStatusException.class, name);
        }
    }

    @Test
    public void theStatusIsWrittenAfterTheTokenPrefix() throws Exception {
        start(ApproovServiceMutator.ALWAYS_PROCEED, Approov.TokenFetchStatus.REJECTED);
        ApproovService.setUseApproovStatusIfNoToken(true);
        ApproovService.setTokenHeader("Authorization-Approov", "Bearer ");
        assertEquals("Bearer REJECTED", header(call(HOST), "Authorization-Approov"));
    }

    @Test
    public void anEmptyTokenKeepsThePrefixWhenTheOptionIsNotSet() throws Exception {
        start(ApproovServiceMutator.ALWAYS_PROCEED, Approov.TokenFetchStatus.REJECTED);
        ApproovService.setTokenHeader("Authorization-Approov", "Bearer ");
        assertEquals("Bearer ", header(call(HOST), "Authorization-Approov"));
    }

    @Test
    public void theOptionNeverReplacesARealToken() throws Exception {
        start(ApproovServiceMutator.ALWAYS_PROCEED, Approov.TokenFetchStatus.SUCCESS);
        ApproovService.setUseApproovStatusIfNoToken(true);
        String token = header(call(HOST), "Approov-Token");
        assertEquals(TOKEN, token);
        assertNotEquals("SUCCESS", token);
    }

    @Test
    public void unknownUrlAndUnprotectedUrlGetNoStatusEvenWhenTheOptionIsSet() throws Exception {
        for (Approov.TokenFetchStatus tokenStatus : new Approov.TokenFetchStatus[] {
                Approov.TokenFetchStatus.UNKNOWN_URL, Approov.TokenFetchStatus.UNPROTECTED_URL}) {
            for (ApproovServiceMutator mutator : new ApproovServiceMutator[] {ApproovServiceMutator.CLOSE_FAILURE,
                    ApproovServiceMutator.ALWAYS_PROCEED}) {
                start(mutator, tokenStatus);
                ApproovService.setUseApproovStatusIfNoToken(true);
                assertNoApproovHeaders(mutator + " " + tokenStatus, call(HOST));
            }
        }
    }

    @Test
    public void aNullTokenHeaderSendsNoTokenHeaderOnAnyStatus() throws Exception {
        start(ApproovServiceMutator.ALWAYS_PROCEED, Approov.TokenFetchStatus.REJECTED);
        ApproovService.setTokenHeader(null, null);
        assertTrue(call(HOST).keys().isEmpty());
        status.tokenStatus = Approov.TokenFetchStatus.SUCCESS;
        assertNull(header(call(HOST), "Approov-Token"));
    }

    // ---- the decisions themselves, as the interface defines them ----

    @Test
    public void closeFailureDecidesOnTheFetchTokenResultOfTheInterceptor() throws Exception {
        for (Approov.TokenFetchStatus tokenStatus : Approov.TokenFetchStatus.values()) {
            String what = "CLOSE_FAILURE " + tokenStatus;
            Approov.TokenFetchResult result = result(tokenStatus);
            switch (tokenStatus) {
                case SUCCESS:
                case NO_APPROOV_SERVICE:
                    assertTrue(what, ApproovServiceMutator.CLOSE_FAILURE.handleInterceptorFetchTokenResult(result, HOST));
                    break;
                case UNKNOWN_URL:
                case UNPROTECTED_URL:
                    assertFalse(what, ApproovServiceMutator.CLOSE_FAILURE.handleInterceptorFetchTokenResult(result, HOST));
                    break;
                default:
                    try {
                        ApproovServiceMutator.CLOSE_FAILURE.handleInterceptorFetchTokenResult(result, HOST);
                        fail(what + " must throw");
                    } catch (ApproovFetchStatusException e) {
                        assertSame(what, tokenStatus, e.getTokenFetchStatus());
                        boolean network = ApproovServiceMutator.isNetworkFailure(tokenStatus);
                        assertEquals(what, network, e instanceof ApproovNetworkException);
                    }
            }
        }
    }

    @Test
    public void alwaysProceedDecidesOnTheFetchTokenResultOfTheInterceptor() throws Exception {
        for (Approov.TokenFetchStatus tokenStatus : Approov.TokenFetchStatus.values()) {
            boolean expected = (tokenStatus != Approov.TokenFetchStatus.UNKNOWN_URL)
                    && (tokenStatus != Approov.TokenFetchStatus.UNPROTECTED_URL);
            assertEquals("ALWAYS_PROCEED " + tokenStatus, expected,
                    ApproovServiceMutator.ALWAYS_PROCEED.handleInterceptorFetchTokenResult(result(tokenStatus), HOST));
        }
    }

    @Test
    public void bothStandardMutatorsSubstituteASecureStringOnSuccessOnly() throws Exception {
        for (ApproovServiceMutator mutator : new ApproovServiceMutator[] {ApproovServiceMutator.CLOSE_FAILURE,
                ApproovServiceMutator.ALWAYS_PROCEED}) {
            for (Approov.TokenFetchStatus secureStatus : Approov.TokenFetchStatus.values()) {
                assertEquals(mutator + " " + secureStatus, secureStatus == Approov.TokenFetchStatus.SUCCESS,
                        mutator.handleInterceptorHeaderSubstitutionResult(result(secureStatus), "x-api-key"));
            }
        }
    }

    @Test
    public void theStandardMutatorsAreNamedAndDefaultIsCloseFailure() {
        assertEquals("ApproovServiceMutator.CLOSE_FAILURE", ApproovServiceMutator.CLOSE_FAILURE.toString());
        assertEquals("ApproovServiceMutator.ALWAYS_PROCEED", ApproovServiceMutator.ALWAYS_PROCEED.toString());
        assertSame(ApproovServiceMutator.CLOSE_FAILURE, ApproovServiceMutator.DEFAULT);
        assertNotNull(ApproovServiceMutator.ALWAYS_PROCEED);
    }
}
