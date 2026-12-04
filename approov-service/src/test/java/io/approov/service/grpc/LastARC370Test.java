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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.criticalblue.approovsdk.Approov;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import io.grpc.Metadata;

/**
 * ApproovService.getLastARC returns the ARC of the most recent token, secure string or custom JWT
 * fetch made by the layer, and makes no SDK call of its own. A fetch that carries no ARC clears
 * the value, as the ARC belongs to the last fetch, and a rejected call still records it, so that
 * the app can read it after the failure.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class LastARC370Test extends RequestPathTestBase {
    private StatusSdk status;

    private void start() {
        startProtected("the-key", "the-secret");
        status = useStatusSdk();
        status.tokenStatus = Approov.TokenFetchStatus.SUCCESS;
        status.tokenValue = "token";
    }

    private int fetchCalls() {
        int n = 0;
        for (String call : sdk.snapshot()) {
            if (call.startsWith("fetch"))
                n++;
        }
        return n;
    }

    @Test
    public void theARCIsEmptyBeforeAnyFetch() {
        assertEquals("", ApproovService.getLastARC());
        start();
        assertEquals("", ApproovService.getLastARC());
    }

    @Test
    public void theARCOfTheTokenFetchOfACallIsRecorded() throws Exception {
        start();
        status.tokenARC = "ARC-TOKEN-1";
        call(HOST);
        assertEquals("ARC-TOKEN-1", ApproovService.getLastARC());
    }

    @Test
    public void readingTheARCMakesNoSdkCall() throws Exception {
        start();
        status.tokenARC = "ARC-TOKEN-1";
        call(HOST);
        int before = sdk.snapshot().size();
        int fetchesBefore = fetchCalls();

        assertEquals("ARC-TOKEN-1", ApproovService.getLastARC());
        assertEquals("ARC-TOKEN-1", ApproovService.getLastARC());

        assertEquals("no SDK call at all: " + sdk.snapshot(), before, sdk.snapshot().size());
        assertEquals(fetchesBefore, fetchCalls());
    }

    @Test
    public void eachFetchReplacesTheARC() throws Exception {
        start();
        status.tokenARC = "ARC-TOKEN-1";
        call(HOST);
        status.tokenARC = "ARC-TOKEN-2";
        call(HOST);
        assertEquals("ARC-TOKEN-2", ApproovService.getLastARC());
    }

    @Test
    public void aFetchWithNoARCClearsThePreviousValue() throws Exception {
        start();
        status.tokenARC = "ARC-TOKEN-1";
        call(HOST);
        status.tokenARC = "";
        call(HOST);
        assertEquals("", ApproovService.getLastARC());
    }

    @Test
    public void theSecureStringFetchOfACallIsTheLastFetch() throws Exception {
        start();
        ApproovService.addSubstitutionHeader("x-api-key", null);
        status.tokenARC = "ARC-TOKEN-1";
        status.secureStatus = Approov.TokenFetchStatus.UNKNOWN_KEY;
        status.secureARC = "ARC-SECURE-1";
        Metadata headers = new Metadata();
        headers.put(key("x-api-key"), "not-a-secret-key");
        ApproovService.addApproov(HOST, PATH, headers);
        assertEquals("ARC-SECURE-1", ApproovService.getLastARC());
    }

    @Test
    public void aRejectedCallStillRecordsItsARC() {
        start();
        status.tokenStatus = Approov.TokenFetchStatus.REJECTED;
        status.tokenARC = "ARC-REJECTED";
        try {
            call(HOST);
            fail("CLOSE_FAILURE must abort the call");
        } catch (ApproovException expected) {
            // the app reads the ARC after the failure
        }
        assertEquals("ARC-REJECTED", ApproovService.getLastARC());
    }

    @Test
    public void aCallToAHostThatIsNotAnApiDomainStillRecordsItsARC() throws Exception {
        start();
        status.tokenStatus = Approov.TokenFetchStatus.REJECTED;
        status.tokenARC = "ARC-OTHER-HOST";
        call("other.example.com");
        assertEquals("ARC-OTHER-HOST", ApproovService.getLastARC());
    }

    @Test
    public void theDirectMethodsRecordTheARC() throws Exception {
        start();
        status.tokenARC = "ARC-DIRECT-TOKEN";
        ApproovService.fetchToken("https://" + HOST + "/v1");
        assertEquals("ARC-DIRECT-TOKEN", ApproovService.getLastARC());

        status.secureStatus = Approov.TokenFetchStatus.UNKNOWN_KEY;
        status.secureARC = "ARC-DIRECT-SECURE";
        ApproovService.fetchSecureString("missing-key", null);
        assertEquals("ARC-DIRECT-SECURE", ApproovService.getLastARC());

        ApproovService.precheck();
        assertEquals("ARC-DIRECT-SECURE", ApproovService.getLastARC());
    }

    @Test
    public void aFailedDirectFetchRecordsTheARCBeforeItThrows() {
        start();
        status.secureStatus = Approov.TokenFetchStatus.REJECTED;
        status.secureARC = "ARC-DIRECT-REJECTED";
        try {
            ApproovService.fetchSecureString("the-key", null);
            fail("a rejected secure string must throw");
        } catch (ApproovException expected) {
            // the ARC is still available
        }
        assertEquals("ARC-DIRECT-REJECTED", ApproovService.getLastARC());
    }

    @Test
    public void anSdkFailureKeepsThePreviousARC() throws Exception {
        start();
        status.tokenARC = "ARC-TOKEN-1";
        call(HOST);
        RecordingSdk.install(new RecordingSdk() {
            @Override
            public Approov.TokenFetchResult fetchApproovTokenAndWait(String url) {
                throw new IllegalStateException("sdk down in test");
            }
        });
        try {
            call(HOST);
            fail("an SDK failure must abort the call");
        } catch (ApproovException expected) {
            // no fetch result, so no ARC
        }
        assertEquals("ARC-TOKEN-1", ApproovService.getLastARC());
    }

    @Test
    public void initializeResetsTheARC() throws Exception {
        start();
        status.tokenARC = "ARC-TOKEN-1";
        call(HOST);
        assertTrue(!ApproovService.getLastARC().isEmpty());

        ApproovService.initialize(context, CONFIG);
        assertEquals("", ApproovService.getLastARC());
    }

    @Test
    public void theBypassModeHasNoARC() throws Exception {
        ApproovService.initialize(context, "");
        call(HOST);
        assertEquals("", ApproovService.getLastARC());
    }
}
