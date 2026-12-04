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

import android.content.Context;

import androidx.test.core.app.ApplicationProvider;

import com.criticalblue.approovsdk.Approov;
import com.criticalblue.minisdk.testing.AttesterProxyController;

import org.junit.After;
import org.junit.Before;

import java.util.UUID;

import io.grpc.Metadata;

/**
 * The common set up of the request path tests. Each test starts with a new mini SDK and a
 * service layer that is not initialized, and a RecordingSdk is installed. A test that needs
 * Approov protection calls startProtected, which loads a scenario where the test host is a
 * protected domain with an empty pin list, and initializes the service layer. An SDK hook
 * that answers with a chosen status (StatusSdk) is also defined here.
 */
abstract class RequestPathTestBase {
    static final String CONFIG = "#test-account#mAxOF0ekJUOC36J5XWmVmVipOcUoEdMjhPSp2FVtyTo=";
    static final String OTHER_CONFIG = "#test-account-other#mAxOF0ekJUOC36J5XWmVmVipOcUoEdMjhPSp2FVtyTo=";
    static final String HOST = "grpc.example.com";
    static final String PATH = "/pkg.Service/Method";

    Context context;
    RecordingSdk sdk;

    @Before
    public void setUpBase() {
        context = ApplicationProvider.getApplicationContext();
        AttesterProxyController.reset();
        // each test starts as a new process, so the SDK holds no configuration
        AttesterProxyController.resetSdkForTesting();
        ApproovService.resetForTesting();
        sdk = RecordingSdk.install();
    }

    @After
    public void tearDownBase() {
        RecordingSdk.uninstall();
        AttesterProxyController.reset();
        AttesterProxyController.resetSdkForTesting();
        ApproovService.resetForTesting();
    }

    /**
     * Loads a scenario where HOST is a protected domain with an empty pin list, so that it is an
     * Approov API domain, and the given secure strings are defined.
     *
     * @param secureStrings secure string keys and values, alternating
     */
    static void loadScenario(String... secureStrings) {
        StringBuilder strings = new StringBuilder();
        for (int i = 0; i + 1 < secureStrings.length; i += 2) {
            if (strings.length() > 0)
                strings.append(", ");
            strings.append('"').append(secureStrings[i]).append("\": \"").append(secureStrings[i + 1]).append('"');
        }
        // a case name of its own, as the mini SDK keeps the secure strings of a case by name
        String name = "grpc-request-path-" + UUID.randomUUID();
        AttesterProxyController.loadScenarioJson("{\"activeCase\": \"" + name + "\", \"cases\": {\"" + name + "\": {"
                + "\"protectedDomains\": [\"" + HOST + "\"],"
                + "\"pins\": {\"public-key-sha256\": {\"" + HOST + "\": []}},"
                + "\"initialSecureStrings\": {" + strings + "}}}}");
    }

    /**
     * Loads the scenario and initializes the service layer with Approov protection enabled.
     *
     * @param secureStrings secure string keys and values, alternating
     */
    void startProtected(String... secureStrings) {
        loadScenario(secureStrings);
        ApproovService.initialize(context, CONFIG);
    }

    /**
     * Installs an SDK hook that answers with the statuses a test sets, and makes it the recording SDK.
     *
     * @return the hook
     */
    StatusSdk useStatusSdk() {
        StatusSdk status = RecordingSdk.install(new StatusSdk());
        sdk = status;
        return status;
    }

    static Metadata.Key<String> key(String name) {
        return Metadata.Key.of(name, Metadata.ASCII_STRING_MARSHALLER);
    }

    static String header(Metadata metadata, String name) {
        return metadata.get(key(name));
    }

    /**
     * Adds the Approov protection to new metadata for a call to the given host.
     *
     * @param host is the host of the call
     * @return the metadata after the call was processed
     * @throws ApproovException if the call is aborted
     */
    static Metadata call(String host) throws ApproovException {
        Metadata metadata = new Metadata();
        ApproovService.addApproov(host, PATH, metadata);
        return metadata;
    }

    /**
     * Makes a fetch result as the SDK makes one, with the given status, token and ARC.
     *
     * @param status is the fetch status
     * @param token is the token, or an empty string for none
     * @param arc is the ARC, or an empty string for none
     * @return the fetch result
     */
    static Approov.TokenFetchResult result(Approov.TokenFetchStatus status, String token, String arc) {
        try {
            java.lang.reflect.Constructor<Approov.TokenFetchResult> constructor =
                    Approov.TokenFetchResult.class.getDeclaredConstructor(Approov.TokenFetchStatus.class,
                            String.class, String.class, String.class, String.class, String.class,
                            boolean.class, boolean.class, byte[].class);
            constructor.setAccessible(true);
            return constructor.newInstance(status, token, null, null, arc, "", false, false, null);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("the mini-SDK TokenFetchResult constructor changed", e);
        }
    }

    static Approov.TokenFetchResult result(Approov.TokenFetchStatus status) {
        return result(status, "", "");
    }

    /**
     * An SDK hook that answers every token fetch and every secure string fetch with a fixed status
     * and no value while a status is set, and lets the mini SDK answer when it is not set.
     */
    static class StatusSdk extends RecordingSdk {
        volatile Approov.TokenFetchStatus tokenStatus;
        volatile String tokenValue = "";
        volatile String tokenARC = "";
        volatile Approov.TokenFetchStatus secureStatus;
        volatile String secureARC = "";

        @Override
        public Approov.TokenFetchResult fetchApproovTokenAndWait(String url) {
            Approov.TokenFetchStatus answer = tokenStatus;
            if (answer == null)
                return super.fetchApproovTokenAndWait(url);
            calls.add("fetchApproovTokenAndWait:" + url);
            return result(answer, tokenValue, tokenARC);
        }

        @Override
        public Approov.TokenFetchResult fetchSecureStringAndWait(String key, String newDefinition) {
            Approov.TokenFetchStatus answer = secureStatus;
            if (answer == null)
                return super.fetchSecureStringAndWait(key, newDefinition);
            calls.add("fetchSecureStringAndWait:" + key);
            return result(answer, "", secureARC);
        }
    }
}
