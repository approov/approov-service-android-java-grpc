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

import com.criticalblue.minisdk.testing.AttesterProxyController;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Collections;

import io.grpc.Metadata;

/**
 * The names that all the Approov packages share, and the deprecated names that delegate to them.
 * The token header and its prefix, the trace ID header, the two service flags and the install
 * attributes are tested, with the headers as they are on the wire. The empty trace ID header is
 * intentionally not sent in this package: a call carries the trace ID header only when the SDK
 * gives a trace ID, as message signing cannot cover an empty header value.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
@SuppressWarnings("deprecation")
public class SharedNames370Test extends RequestPathTestBase {
    // makes the next token fetch of the mini SDK succeed with the given trace ID
    private static void nextTraceID(String traceID) {
        AttesterProxyController.setNextAttestationDirectiveJson("{\"operation\":\"fetchApproovToken\","
                + "\"response\":{\"status\":\"SUCCESS\",\"traceID\":\"" + traceID + "\"}}");
    }

    // ---- token header and prefix ----

    @Test
    public void theTokenHeaderDefaultsAreTheShared370Names() {
        assertEquals("Approov-Token", ApproovService.getTokenHeader());
        assertEquals("", ApproovService.getTokenPrefix());
        assertEquals("Approov-TraceID", ApproovService.getTraceIDHeader());
    }

    @Test
    public void setTokenHeaderSetsTheHeaderAndThePrefix() {
        ApproovService.setTokenHeader("Authorization-Approov", "Bearer ");
        assertEquals("Authorization-Approov", ApproovService.getTokenHeader());
        assertEquals("Bearer ", ApproovService.getTokenPrefix());
    }

    @Test
    public void aNullPrefixIsTheEmptyPrefix() {
        ApproovService.setTokenHeader("Authorization-Approov", "Bearer ");
        ApproovService.setTokenHeader("Authorization-Approov", null);
        assertEquals("", ApproovService.getTokenPrefix());
    }

    @Test
    public void aNullTokenHeaderIsKept() {
        ApproovService.setTokenHeader(null, null);
        assertNull(ApproovService.getTokenHeader());
    }

    @Test
    public void setApproovHeaderDelegatesToSetTokenHeader() {
        ApproovService.setApproovHeader("X-Old-Name", "Token ");
        assertEquals("X-Old-Name", ApproovService.getTokenHeader());
        assertEquals("Token ", ApproovService.getTokenPrefix());
        ApproovService.setApproovHeader("X-Old-Name", null);
        assertEquals("", ApproovService.getTokenPrefix());
    }

    @Test
    public void theTokenHeaderAndPrefixAreUsedOnTheCall() throws Exception {
        startProtected();
        ApproovService.setTokenHeader("Authorization-Approov", "Bearer ");
        Metadata headers = call(HOST);
        String value = header(headers, "Authorization-Approov");
        assertTrue(String.valueOf(value), value.startsWith("Bearer "));
        assertTrue(value.length() > "Bearer ".length());
        assertNull("the default header is not sent as well", header(headers, "Approov-Token"));
    }

    @Test
    public void aNullTokenHeaderSendsNoTokenHeader() throws Exception {
        startProtected();
        ApproovService.setTokenHeader(null, null);
        assertNull(header(call(HOST), "Approov-Token"));
    }

    @Test
    public void theTokenHeaderIsSingleValued() throws Exception {
        startProtected();
        Metadata headers = new Metadata();
        headers.put(key("approov-token"), "stale-value");
        ApproovService.addApproov(HOST, PATH, headers);
        int values = 0;
        for (String ignored : headers.getAll(key("approov-token")))
            values++;
        assertEquals(1, values);
        assertFalse("stale-value".equals(header(headers, "Approov-Token")));
    }

    // ---- trace ID header ----

    @Test
    public void setTraceIDHeaderSetsAndGetTraceIDHeaderReturns() {
        ApproovService.setTraceIDHeader("X-Trace");
        assertEquals("X-Trace", ApproovService.getTraceIDHeader());
        ApproovService.setTraceIDHeader(null);
        assertNull(ApproovService.getTraceIDHeader());
    }

    @Test
    public void setApproovTraceIDHeaderDelegatesToSetTraceIDHeader() {
        ApproovService.setApproovTraceIDHeader("X-Old-Trace");
        assertEquals("X-Old-Trace", ApproovService.getTraceIDHeader());
        ApproovService.setApproovTraceIDHeader(null);
        assertNull(ApproovService.getTraceIDHeader());
    }

    @Test
    public void theTraceIDIsSentOnTheDefaultOrTheChosenHeader() throws Exception {
        startProtected();
        nextTraceID("TRACE-1");
        Metadata headers = call(HOST);
        assertEquals("TRACE-1", header(headers, "Approov-TraceID"));

        ApproovService.setTraceIDHeader("X-Trace");
        nextTraceID("TRACE-2");
        Metadata custom = call(HOST);
        assertEquals("TRACE-2", header(custom, "X-Trace"));
        assertNull(header(custom, "Approov-TraceID"));
    }

    @Test
    public void aNullTraceIDHeaderSendsNoTraceID() throws Exception {
        startProtected();
        ApproovService.setTraceIDHeader(null);
        nextTraceID("TRACE-1");
        Metadata headers = call(HOST);
        assertNull(header(headers, "Approov-TraceID"));
        assertNotNull(header(headers, "Approov-Token"));
    }

    @Test
    public void anEmptyTraceIDIsNotSentInThisPackage() throws Exception {
        startProtected();
        nextTraceID("");
        Metadata headers = call(HOST);
        assertNotNull(header(headers, "Approov-Token"));
        assertFalse("no empty trace ID header", headers.containsKey(key("Approov-TraceID")));
    }

    // ---- the two flags ----

    @Test
    public void theFlagsFollowTheInitializeMode() {
        assertFalse(ApproovService.isApproovServiceEnabled());
        assertFalse(ApproovService.isApproovProtectionEnabled());

        ApproovService.initialize(context, "");
        assertTrue(ApproovService.isApproovServiceEnabled());
        assertFalse(ApproovService.isApproovProtectionEnabled());

        ApproovService.initialize(context, CONFIG);
        assertTrue(ApproovService.isApproovServiceEnabled());
        assertTrue(ApproovService.isApproovProtectionEnabled());
        assertTrue(ApproovService.isInitialized());
        assertTrue(ApproovService.isApproovEnabled());
    }

    // ---- install attributes ----

    @Test
    public void setInstallAttributesNeedsApproovProtection() {
        assertThrows(ApproovException.class, () -> ApproovService.setInstallAttributes("attrs"));
        ApproovService.initialize(context, "");
        assertThrows(ApproovException.class, () -> ApproovService.setInstallAttributes("attrs"));
        assertEquals(Collections.<String>emptyList(), sdk.snapshot());
    }

    @Test
    public void setInstallAttributesReachesTheSdk() throws Exception {
        ApproovService.initialize(context, CONFIG);
        sdk = RecordingSdk.install(new RecordingSdk() {
            @Override
            public void setInstallAttrsInToken(String attributes) {
                calls.add("setInstallAttrsInToken:" + attributes);
            }
        });
        ApproovService.setInstallAttributes("signed-attributes");
        assertEquals(Collections.singletonList("setInstallAttrsInToken:signed-attributes"), sdk.snapshot());
    }

    @Test
    public void anSdkFailureOfSetInstallAttributesIsAnApproovExceptionWithItsCause() {
        ApproovService.initialize(context, CONFIG);
        IllegalArgumentException sdkFailure = new IllegalArgumentException("attributes rejected in test");
        RecordingSdk.install(new RecordingSdk() {
            @Override
            public void setInstallAttrsInToken(String attributes) {
                throw sdkFailure;
            }
        });
        ApproovException e = assertThrows(ApproovException.class, () -> ApproovService.setInstallAttributes("bad"));
        assertSame(sdkFailure, e.getCause());
    }

    @Test
    public void theOlderInstallAttributesNameStillReachesTheSdk() throws Exception {
        ApproovService.initialize(context, CONFIG);
        sdk = RecordingSdk.install(new RecordingSdk() {
            @Override
            public void setInstallAttrsInToken(String attributes) {
                calls.add("setInstallAttrsInToken:" + attributes);
            }
        });
        ApproovService.setInstallAttrsInToken("signed-attributes");
        assertEquals(Collections.singletonList("setInstallAttrsInToken:signed-attributes"), sdk.snapshot());
    }

    // ---- the header reset ----

    @Test
    public void initializeResetsTheNamesToTheDefaults() {
        ApproovService.setTokenHeader("X-Changed", "Prefix ");
        ApproovService.setTraceIDHeader("X-Changed-Trace");

        ApproovService.initialize(context, CONFIG);

        assertEquals("Approov-Token", ApproovService.getTokenHeader());
        assertEquals("", ApproovService.getTokenPrefix());
        assertEquals("Approov-TraceID", ApproovService.getTraceIDHeader());
    }
}
