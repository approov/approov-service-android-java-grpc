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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.criticalblue.approovsdk.Approov;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.grpc.Metadata;

/**
 * A token fetch failure says nothing about the host, so a call to a host that is not an Approov
 * API domain, which is a host that is not a key of the SDK pin set, is sent untouched whatever the
 * standard mutators decide. Only an exception of the app's own mutator aborts it. The match of
 * the host with the keys of the pin set ignores the case and one trailing dot, and the "*" key of
 * the managed trust roots is never a host.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class NonApiHost370Test extends RequestPathTestBase {
    private static final String OTHER_HOST = "other.example.com";
    private static final String[] FAILURES = {"NO_APPROOV_SERVICE", "NO_NETWORK", "POOR_NETWORK", "MITM_DETECTED",
            "REJECTED", "DISABLED", "INTERNAL_ERROR", "BAD_URL"};

    private StatusSdk status;

    private void start(ApproovServiceMutator mutator, String tokenStatus) {
        startProtected("the-key", "the-secret");
        status = useStatusSdk();
        status.tokenStatus = Approov.TokenFetchStatus.valueOf(tokenStatus);
        ApproovService.setServiceMutator(mutator);
    }

    private static Metadata appMetadata() {
        Metadata metadata = new Metadata();
        metadata.put(key("x-app"), "1");
        metadata.put(key("api-key"), "the-key");
        return metadata;
    }

    private static void assertUntouched(String what, Metadata headers) {
        assertEquals(what, new java.util.HashSet<>(Arrays.asList("x-app", "api-key")), headers.keys());
        assertEquals(what, "1", header(headers, "x-app"));
        assertEquals(what, "the-key", header(headers, "api-key"));
    }

    @Test
    public void aFailureForAHostThatIsNotAnApiDomainLeavesTheMetadataUntouched() throws Exception {
        for (ApproovServiceMutator mutator : new ApproovServiceMutator[] {ApproovServiceMutator.CLOSE_FAILURE,
                ApproovServiceMutator.ALWAYS_PROCEED}) {
            for (boolean useStatus : new boolean[] {false, true}) {
                for (String name : FAILURES) {
                    start(mutator, name);
                    ApproovService.addSubstitutionHeader("api-key", null);
                    ApproovService.setUseApproovStatusIfNoToken(useStatus);
                    Metadata headers = appMetadata();
                    ApproovService.addApproov(OTHER_HOST, PATH, headers);
                    assertUntouched(mutator + " " + name + " status " + useStatus, headers);
                }
            }
        }
    }

    @Test
    public void aFailureForAnApiDomainIsStillADecisionOfTheMutator() throws Exception {
        start(ApproovServiceMutator.CLOSE_FAILURE, "REJECTED");
        try {
            call(HOST);
            fail("CLOSE_FAILURE must abort a call to an API domain");
        } catch (ApproovFetchStatusException e) {
            assertSame(Approov.TokenFetchStatus.REJECTED, e.getTokenFetchStatus());
        }

        start(ApproovServiceMutator.ALWAYS_PROCEED, "REJECTED");
        assertEquals("", header(call(HOST), "Approov-Token"));
    }

    @Test
    public void theHostMatchIgnoresTheCaseAndOneTrailingDot() throws Exception {
        start(ApproovServiceMutator.CLOSE_FAILURE, "REJECTED");
        for (String host : new String[] {"GRPC.EXAMPLE.COM", "Grpc.Example.Com.", HOST + "."}) {
            try {
                call(host);
                fail(host + " is an API domain, so CLOSE_FAILURE must abort the call");
            } catch (ApproovFetchStatusException e) {
                assertSame(host, Approov.TokenFetchStatus.REJECTED, e.getTokenFetchStatus());
            }
        }
        // two trailing dots, or a host that only contains the name, are other hosts
        for (String host : new String[] {HOST + "..", "sub." + HOST, "x" + HOST}) {
            assertTrue(host, call(host).keys().isEmpty());
        }
    }

    @Test
    public void aMutatorThatLetsTheCallProceedCannotAddHeadersToAHostThatIsNotAnApiDomain() throws Exception {
        start(new ApproovServiceMutator() {
            @Override
            public boolean handleInterceptorFetchTokenResult(Approov.TokenFetchResult approovResults, String url) {
                return true;
            }
        }, "REJECTED");
        Metadata headers = appMetadata();
        ApproovService.addSubstitutionHeader("api-key", null);
        ApproovService.addApproov(OTHER_HOST, PATH, headers);
        assertUntouched("custom mutator", headers);
    }

    @Test
    public void theMutatorOfTheAppIsStillConsultedAndMayAbort() {
        ApproovException abort = new ApproovException("app policy: abort");
        start(new ApproovServiceMutator() {
            @Override
            public boolean handleInterceptorFetchTokenResult(Approov.TokenFetchResult approovResults, String url)
                    throws ApproovException {
                throw abort;
            }
        }, "REJECTED");
        try {
            call(OTHER_HOST);
            fail("the exception of the app must abort the call");
        } catch (ApproovException e) {
            assertSame(abort, e);
        }
    }

    @Test
    public void theStandardDecisionsAreConsultedButNeverAbortForAHostThatIsNotAnApiDomain() throws Exception {
        List<String> consulted = new ArrayList<>();
        start(new ApproovServiceMutator() {
            @Override
            public boolean handleInterceptorFetchTokenResult(Approov.TokenFetchResult approovResults, String url)
                    throws ApproovException {
                consulted.add(url);
                return ApproovServiceMutator.super.handleInterceptorFetchTokenResult(approovResults, url);
            }
        }, "REJECTED");
        // the standard decision throws, and the call is sent untouched
        Metadata headers = call(OTHER_HOST);
        assertTrue(headers.keys().isEmpty());
        assertEquals(Collections.singletonList(OTHER_HOST), consulted);
    }

    // ---- the pin set ----

    // an SDK hook that answers getPins with a fixed pin set
    private static final class PinsSdk extends RecordingSdk {
        final Map<String, List<String>> pins;

        PinsSdk(Map<String, List<String>> pins) {
            this.pins = pins;
        }

        @Override
        public Map<String, List<String>> getPins(String pinType) {
            calls.add("getPins:" + pinType);
            return pins;
        }
    }

    @Test
    public void theWildcardKeyOfTheManagedTrustRootsIsNeverAHost() {
        Map<String, List<String>> pins = new HashMap<>();
        pins.put("*", Collections.singletonList("pin-for-all"));
        pins.put("Pinned.Example.com", Collections.<String>emptyList());
        RecordingSdk.install(new PinsSdk(pins));

        assertFalse(ApproovService.isApproovApiHost("*"));
        assertFalse(ApproovService.isApproovApiHost("any.example.com"));
        assertTrue(ApproovService.isApproovApiHost("pinned.example.com"));
        assertTrue(ApproovService.isApproovApiHost("PINNED.EXAMPLE.COM."));
    }

    @Test
    public void aNullHostAndAnEmptyOrMissingPinSetListNoHost() {
        assertFalse(ApproovService.isApproovApiHost(null));
        RecordingSdk.install(new PinsSdk(Collections.<String, List<String>>emptyMap()));
        assertFalse(ApproovService.isApproovApiHost(HOST));
        RecordingSdk.install(new PinsSdk(null));
        assertFalse(ApproovService.isApproovApiHost(HOST));
    }

    @Test
    public void aPinSetThatCannotBeReadListsNoHost() {
        RecordingSdk.install(new RecordingSdk() {
            @Override
            public Map<String, List<String>> getPins(String pinType) {
                throw new IllegalStateException("pins unreadable in test");
            }
        });
        assertFalse(ApproovService.isApproovApiHost(HOST));
    }

    @Test
    public void theLookupReadsThePublicKeyPins() {
        PinsSdk pinsSdk = RecordingSdk.install(new PinsSdk(Collections.singletonMap(HOST, Collections.<String>emptyList())));
        assertTrue(ApproovService.isApproovApiHost(HOST));
        assertEquals(Collections.singletonList("getPins:public-key-sha256"), pinsSdk.snapshot());
    }

    @Test
    public void aSuccessForAHostThatIsNotAnApiDomainStillGetsItsToken() throws Exception {
        // the pin set only decides what happens to a failure; a token the SDK issued is sent
        start(ApproovServiceMutator.CLOSE_FAILURE, "NO_APPROOV_SERVICE");
        status.tokenStatus = Approov.TokenFetchStatus.SUCCESS;
        status.tokenValue = "issued-token";
        assertEquals("issued-token", header(call(OTHER_HOST), "Approov-Token"));
        assertNull(header(call(OTHER_HOST), "Approov-TraceID"));
    }
}
