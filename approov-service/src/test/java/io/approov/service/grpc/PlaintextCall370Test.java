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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.criticalblue.approovsdk.Approov;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.HashSet;

import io.grpc.Metadata;

/**
 * The SDK gets the URL "https://host[:port]" for a call that uses TLS and "http://host[:port]" for a call
 * that does not, with the default port of the scheme left out. A call without TLS to an Approov API domain
 * fails under CLOSE_FAILURE. Under ALWAYS_PROCEED it goes out with no Approov change, whatever status the
 * SDK gives: no token or trace header, no secure string and no signature.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class PlaintextCall370Test extends RequestPathTestBase {
    private static final String PLACEHOLDER = "api-key-placeholder";
    private static final String SECRET = "real-api-key-value";

    private StatusSdk start(Approov.TokenFetchStatus tokenStatus) {
        startProtected(PLACEHOLDER, SECRET);
        StatusSdk status = useStatusSdk();
        status.tokenStatus = tokenStatus;
        status.tokenValue = (tokenStatus == Approov.TokenFetchStatus.SUCCESS) ? "token-value" : "";
        status.tokenARC = "";
        ApproovService.addSubstitutionHeader("x-api-key", null);
        return status;
    }

    private static Metadata appMetadata() {
        Metadata metadata = new Metadata();
        metadata.put(key("x-api-key"), PLACEHOLDER);
        metadata.put(key("x-app"), "app-value");
        return metadata;
    }

    private static void assertUntouched(String context, Metadata metadata) {
        assertEquals(context, new HashSet<>(Arrays.asList("x-api-key", "x-app")), metadata.keys());
        assertEquals(context, PLACEHOLDER, header(metadata, "x-api-key"));
        assertEquals(context, "app-value", header(metadata, "x-app"));
    }

    @Test
    public void aCallWithTlsGivesTheSdkAnHttpsUrl() throws Exception {
        StatusSdk status = start(Approov.TokenFetchStatus.SUCCESS);
        ApproovService.addApproov(HOST, 443, PATH, appMetadata(), true);
        ApproovService.addApproov(HOST, 8443, PATH, appMetadata(), true);
        ApproovService.addApproov(HOST, -1, PATH, appMetadata(), true);
        assertTrue(status.snapshot().toString(), status.snapshot().containsAll(Arrays.asList(
                "fetchApproovTokenAndWait:https://" + HOST,
                "fetchApproovTokenAndWait:https://" + HOST + ":8443")));
        assertEquals(status.snapshot().toString(), 3, status.count("fetchApproovTokenAndWait"));
    }

    @Test
    public void aCallWithoutTlsGivesTheSdkAnHttpUrl() throws Exception {
        StatusSdk status = start(Approov.TokenFetchStatus.SUCCESS);
        ApproovService.setServiceMutator(ApproovServiceMutator.ALWAYS_PROCEED);
        ApproovService.addApproov(HOST, 80, PATH, appMetadata(), false);
        ApproovService.addApproov(HOST, 8080, PATH, appMetadata(), false);
        assertTrue(status.snapshot().toString(), status.snapshot().containsAll(Arrays.asList(
                "fetchApproovTokenAndWait:http://" + HOST,
                "fetchApproovTokenAndWait:http://" + HOST + ":8080")));
    }

    @Test
    public void closeFailureFailsACallWithoutTlsToAnApiDomain() {
        start(Approov.TokenFetchStatus.BAD_URL);
        Metadata metadata = appMetadata();
        try {
            ApproovService.addApproov(HOST, -1, PATH, metadata, false);
            fail("a call without TLS to an Approov API domain must fail under CLOSE_FAILURE");
        } catch (ApproovFetchStatusException e) {
            assertEquals(Approov.TokenFetchStatus.BAD_URL, e.getTokenFetchStatus());
        } catch (ApproovException e) {
            fail("unexpected exception " + e);
        }
        assertUntouched("CLOSE_FAILURE", metadata);
    }

    @Test
    public void alwaysProceedSendsACallWithoutTlsUntouched() throws Exception {
        for (Approov.TokenFetchStatus tokenStatus : new Approov.TokenFetchStatus[]{
                Approov.TokenFetchStatus.BAD_URL, Approov.TokenFetchStatus.SUCCESS}) {
            start(tokenStatus);
            ApproovService.setServiceMutator(ApproovDefaultMessageSigning.combined(ApproovServiceMutator.ALWAYS_PROCEED));
            Metadata metadata = appMetadata();
            ApproovService.addApproov(HOST, -1, PATH, metadata, false);
            assertUntouched(String.valueOf(tokenStatus), metadata);
            assertNull(header(metadata, "Approov-Token"));
            assertNull(header(metadata, "Approov-TraceID"));
            assertNull(header(metadata, "signature"));
        }
    }

    @Test
    public void aCallWithoutTlsToAnotherHostIsUntouched() throws Exception {
        start(Approov.TokenFetchStatus.BAD_URL);
        Metadata metadata = appMetadata();
        ApproovService.addApproov("other.example.com", -1, PATH, metadata, false);
        assertUntouched("other host", metadata);
    }
}
