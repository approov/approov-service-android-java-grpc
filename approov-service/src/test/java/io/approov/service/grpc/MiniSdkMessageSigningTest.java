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
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.util.Log;

import androidx.test.core.app.ApplicationProvider;

import com.criticalblue.approovsdk.Approov;
import com.criticalblue.approovsdk.MiniSdkCallHook;
import com.criticalblue.minisdk.testing.AttesterProxyController;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLog;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.PublicKey;
import java.security.Signature;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import io.approov.util.grpc.http.sfv.ByteSequenceItem;
import io.approov.util.grpc.http.sfv.Dictionary;
import io.approov.util.grpc.http.sfv.InnerList;
import io.approov.util.grpc.http.sfv.Item;
import io.approov.util.grpc.http.sfv.Parser;
import io.approov.util.grpc.http.sfv.StringItem;
import io.grpc.Metadata;

/**
 * gRPC message signing with the mini SDK: the combined signer adds both signatures, each verifies against a
 * signature base rebuilt from the metadata and a target URI built here, the signer makes the decisions it
 * is given, and a signature that cannot be produced is logged once per process at a visible level.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class MiniSdkMessageSigningTest {
    private static final String CONFIG = "#test-account#mAxOF0ekJUOC36J5XWmVmVipOcUoEdMjhPSp2FVtyTo=";
    private static final String HOST = "grpc.example.com";
    private static final String PATH = "/package.Service/Method";

    // the mini SDK's default test account message signing key, a test key only and never a real account key
    private static final String MINI_SDK_ACCOUNT_KEY_BASE64 =
            "ajNBV3k2b0ZHSGczOG5ZVG05X0tCaFpVeUR2TFh5S2ZlZHQ4YkpHUXh6b3MzQzVfUVhwZ3B5M0o3eWtyVFM2Rw==";

    private static final Metadata.Key<String> TOKEN = Metadata.Key.of("Approov-Token", Metadata.ASCII_STRING_MARSHALLER);
    private static final Metadata.Key<String> SIGNATURE = Metadata.Key.of("Signature", Metadata.ASCII_STRING_MARSHALLER);
    private static final Metadata.Key<String> SIGNATURE_INPUT =
            Metadata.Key.of("Signature-Input", Metadata.ASCII_STRING_MARSHALLER);

    private Context context;
    private Hook hook;

    // a mini SDK call hook that answers an empty signature for the kinds marked missing, and a fixed server
    // adjusted time if one is set, and otherwise lets the mini SDK answer
    static final class Hook implements MiniSdkCallHook {
        volatile boolean installMissing;
        volatile boolean accountMissing;
        volatile Long serverTime;

        @Override
        public Object onCall(String method, Object[] args, Call sdk) {
            switch (method) {
                case "getInstallMessageSignature":
                    return installMissing ? "" : sdk.proceed(args);
                case "getMessageSignature":
                case "getAccountMessageSignature":
                    return accountMissing ? "" : sdk.proceed(args);
                case "getServerAdjustedCurrentTimeMS":
                    return (serverTime != null) ? serverTime : sdk.proceed(args);
                default:
                    return sdk.proceed(args);
            }
        }
    }

    @Before
    public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        AttesterProxyController.reset();
        AttesterProxyController.resetSdkForTesting();
        // the pin set lists HOST, so that it is an Approov API domain
        AttesterProxyController.loadScenarioJson("{\"activeCase\": \"signing\", \"cases\": {\"signing\": {"
                + "\"protectedDomains\": [\"" + HOST + "\"],"
                + "\"pins\": {\"public-key-sha256\": {\"" + HOST + "\": []}}}}}");
        hook = new Hook();
        AttesterProxyController.setCallHook(hook);
        ApproovService.resetForTesting();
        ApproovService.initialize(context, CONFIG);
        // a first token fetch, so that the account signing key is available to the direct signing
        Approov.fetchApproovTokenAndWait(HOST);
        ApproovLog.setLevel(ApproovLogLevel.DEBUG);
        ApproovDefaultMessageSigning.resetMissingSignatureLogsForTesting();
        ShadowLog.reset();
    }

    @After
    public void tearDown() {
        AttesterProxyController.setCallHook(null);
        AttesterProxyController.reset();
        ApproovService.resetForTesting();
        ApproovDefaultMessageSigning.resetMissingSignatureLogsForTesting();
        ShadowLog.reset();
    }

    // protects a call to the host through the full interceptor path, returning its metadata
    private static Metadata protect(int port) throws ApproovException {
        Metadata headers = new Metadata();
        ApproovService.addApproov(HOST, port, PATH, headers);
        return headers;
    }

    // signs a call that carries the token header directly with the signer, returning its metadata
    private static Metadata sign(ApproovDefaultMessageSigning signer, String host, int port) throws ApproovException {
        Metadata headers = new Metadata();
        headers.put(TOKEN, "token");
        ApproovRequestMutations changes = new ApproovRequestMutations();
        changes.setTokenHeaderKey("Approov-Token");
        signer.handleInterceptorProcessedRequest(new ApproovServiceMutator.ApproovRequest(host, port, PATH, headers),
                changes);
        return headers;
    }

    // the members of a dictionary header, by name, in order
    private static List<String> members(String header) {
        return new ArrayList<>(Parser.parseDictionary(header).get().keySet());
    }

    /**
     * Verifies every signature of the metadata against a signature base rebuilt from the metadata alone,
     * with the target URI given.
     *
     * @param headers is the metadata of the signed call
     * @param targetUri is the target URI the call is expected to be signed with
     * @return the number of signatures verified
     */
    private static int verify(Metadata headers, String targetUri) throws Exception {
        Dictionary inputs = Parser.parseDictionary(headers.get(SIGNATURE_INPUT));
        Dictionary signatures = Parser.parseDictionary(headers.get(SIGNATURE));
        assertEquals(inputs.get().keySet(), signatures.get().keySet());
        for (String member : inputs.get().keySet()) {
            InnerList covered = (InnerList) inputs.get().get(member);
            StringBuilder base = new StringBuilder();
            for (Item<?> item : covered.get()) {
                String component = ((StringItem) item).get();
                String value;
                if (component.equals("@method"))
                    value = "POST";
                else if (component.equals("@target-uri"))
                    value = targetUri;
                else
                    value = headers.get(Metadata.Key.of(component, Metadata.ASCII_STRING_MARSHALLER));
                assertNotNull(member + ": component " + component, value);
                base.append('"').append(component).append("\": ").append(value).append('\n');
            }
            base.append("\"@signature-params\": ").append(covered.serialize());
            byte[] message = base.toString().getBytes(StandardCharsets.UTF_8);
            ByteBuffer buffer = ((ByteSequenceItem) signatures.get().get(member)).get();
            byte[] signature = new byte[buffer.remaining()];
            buffer.get(signature);
            String input = covered.serialize();
            if (member.equals(ApproovDefaultMessageSigning.SIG_ID_ACCOUNT)) {
                assertTrue(input, input.contains("alg=\"hmac-sha256\""));
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(Base64.getDecoder().decode(MINI_SDK_ACCOUNT_KEY_BASE64), "HmacSHA256"));
                assertTrue("account signature verifies", Arrays.equals(mac.doFinal(message), signature));
            } else {
                assertEquals(ApproovDefaultMessageSigning.SIG_ID_INSTALL, member);
                assertTrue(input, input.contains("alg=\"ecdsa-p256-sha256\""));
                assertEquals("ecdsa-p256-sha256 is the raw r||s", 64, signature.length);
                PublicKey key = KeyFactory.getInstance("EC").generatePublic(
                        new X509EncodedKeySpec(Base64.getDecoder().decode(Approov.getInstallPublicKey())));
                Signature verifier = Signature.getInstance("SHA256withECDSAinP1363Format");
                verifier.initVerify(key);
                verifier.update(message);
                assertTrue("install signature verifies", verifier.verify(signature));
            }
        }
        return inputs.get().size();
    }

    @Test
    public void combinedSignsWithBothSignaturesThatVerify() throws Exception {
        ApproovService.setServiceMutator(ApproovDefaultMessageSigning.combined());
        Metadata headers = protect(-1);
        assertNotNull(headers.get(TOKEN));
        assertEquals(Arrays.asList("install", "account"), members(headers.get(SIGNATURE_INPUT)));
        assertTrue(headers.get(SIGNATURE), headers.get(SIGNATURE).contains("install=:"));
        assertTrue(headers.get(SIGNATURE), headers.get(SIGNATURE).contains("account=:"));
        assertEquals(2, verify(headers, "https://" + HOST + PATH));
    }

    @Test
    public void theSignedUriHasThePortOnlyIfItIsNotTheDefault() throws Exception {
        ApproovService.setServiceMutator(ApproovDefaultMessageSigning.combined());
        assertEquals(2, verify(protect(443), "https://" + HOST + PATH));
        assertEquals(2, verify(protect(8443), "https://" + HOST + ":8443" + PATH));
        assertEquals(2, verify(sign(ApproovDefaultMessageSigning.combined(), "GRPC.Example.COM", 8443),
                "https://grpc.example.com:8443" + PATH));
    }

    @Test
    public void createdAndExpiresAreTheServerAdjustedTime() throws Exception {
        hook.serverTime = 1700000000123L;
        ApproovService.setServiceMutator(ApproovDefaultMessageSigning.combined());
        String input = protect(-1).get(SIGNATURE_INPUT);
        assertTrue(input, input.contains(";created=1700000000;expires=1700000015;"));
    }

    @Test
    public void aMissingInstallSignatureIsWarnedOnceThenDebug() throws Exception {
        hook.installMissing = true;
        Metadata headers = sign(ApproovDefaultMessageSigning.combined(), HOST, -1);
        assertTrue(headers.get(SIGNATURE), headers.get(SIGNATURE).startsWith("account=:"));
        assertEquals(Collections.singletonList(Log.WARN), levels("install signature"));
        sign(ApproovDefaultMessageSigning.combined(), HOST, -1);
        assertEquals(Collections.singletonList(Log.DEBUG), levels("install signature"));
    }

    @Test
    public void aMissingAccountSignatureIsWarnedOnceThenDebug() throws Exception {
        hook.accountMissing = true;
        Metadata headers = sign(ApproovDefaultMessageSigning.combined(), HOST, -1);
        assertTrue(headers.get(SIGNATURE), headers.get(SIGNATURE).startsWith("install=:"));
        assertEquals(Collections.singletonList(Log.WARN), levels("account signature"));
        sign(ApproovDefaultMessageSigning.combined(), HOST, -1);
        assertEquals(Collections.singletonList(Log.DEBUG), levels("account signature"));
    }

    @Test
    public void whenBothAreMissingTheCallIsUnsignedAndLoggedAsAnErrorOnceThenDebug() throws Exception {
        hook.installMissing = true;
        hook.accountMissing = true;
        Metadata headers = sign(ApproovDefaultMessageSigning.combined(), HOST, -1);
        assertNull(headers.get(SIGNATURE));
        assertNull(headers.get(SIGNATURE_INPUT));
        assertEquals("token", headers.get(TOKEN));
        assertEquals(Collections.singletonList(Log.ERROR), levels("no signature produced"));
        sign(ApproovDefaultMessageSigning.combined(), HOST, -1);
        assertEquals(Collections.singletonList(Log.DEBUG), levels("no signature produced"));
    }

    @Test
    public void theResetRestoresTheFirstTimeLogs() throws Exception {
        hook.installMissing = true;
        sign(ApproovDefaultMessageSigning.combined(), HOST, -1);
        sign(ApproovDefaultMessageSigning.combined(), HOST, -1);
        ShadowLog.reset();
        ApproovDefaultMessageSigning.resetMissingSignatureLogsForTesting();
        sign(ApproovDefaultMessageSigning.combined(), HOST, -1);
        assertEquals(Collections.singletonList(Log.WARN), levels("install signature"));
    }

    // the levels of the message signing lines logged since the last call that contain the text, then clears the log
    private static List<Integer> levels(String text) {
        List<Integer> levels = new ArrayList<>();
        for (ShadowLog.LogItem item : ShadowLog.getLogs()) {
            if (item.msg.startsWith("Message signing:") && item.msg.contains(text))
                levels.add(item.type);
        }
        ShadowLog.reset();
        return levels;
    }

    // a SUCCESS token fetch result from the SDK
    private static Approov.TokenFetchResult success() {
        Approov.TokenFetchResult result = Approov.fetchApproovTokenAndWait(HOST);
        assertSame("control: a SUCCESS result", Approov.TokenFetchStatus.SUCCESS, result.getStatus());
        return result;
    }

    // a NO_NETWORK token fetch result from the SDK
    private static Approov.TokenFetchResult noNetwork() {
        AttesterProxyController.setNextAttestationDirectiveJson(
                "{\"operation\": \"fetchApproovToken\", \"response\": {\"status\": \"NO_NETWORK\"}}");
        Approov.TokenFetchResult result = Approov.fetchApproovTokenAndWait(HOST);
        assertSame("control: a NO_NETWORK result", Approov.TokenFetchStatus.NO_NETWORK, result.getStatus());
        return result;
    }

    // an app mutator that records every hook call with its arguments and decides the opposite of the interface
    // default for a SUCCESS result, so that a decision the signer made itself is told apart from its own
    static final class RecordingDecisions implements ApproovServiceMutator {
        final List<String> hooks = Collections.synchronizedList(new ArrayList<String>());
        final List<Object[]> arguments = Collections.synchronizedList(new ArrayList<Object[]>());

        private void record(String hook, Object... args) {
            hooks.add(hook);
            arguments.add(args);
        }

        @Override
        public void handlePrecheckResult(Approov.TokenFetchResult approovResults) throws ApproovException {
            record("handlePrecheckResult", approovResults);
            throw new ApproovException("decided by handlePrecheckResult");
        }

        @Override
        public void handleFetchTokenResult(Approov.TokenFetchResult approovResults) throws ApproovException {
            record("handleFetchTokenResult", approovResults);
            throw new ApproovException("decided by handleFetchTokenResult");
        }

        @Override
        public void handleFetchSecureStringResult(Approov.TokenFetchResult approovResults, String operation,
                String key) throws ApproovException {
            record("handleFetchSecureStringResult", approovResults, operation, key);
            throw new ApproovException("decided by handleFetchSecureStringResult");
        }

        @Override
        public void handleFetchCustomJWTResult(Approov.TokenFetchResult approovResults) throws ApproovException {
            record("handleFetchCustomJWTResult", approovResults);
            throw new ApproovException("decided by handleFetchCustomJWTResult");
        }

        @Override
        public boolean handleInterceptorShouldProcessRequest(ApproovRequest request) {
            record("handleInterceptorShouldProcessRequest", request);
            return false;
        }

        @Override
        public boolean handleInterceptorFetchTokenResult(Approov.TokenFetchResult approovResults, String url) {
            record("handleInterceptorFetchTokenResult", approovResults, url);
            return false;
        }

        @Override
        public boolean handleInterceptorHeaderSubstitutionResult(Approov.TokenFetchResult approovResults,
                String header) {
            record("handleInterceptorHeaderSubstitutionResult", approovResults, header);
            return false;
        }

        @Override
        public ApproovRequest handleInterceptorProcessedRequest(ApproovRequest request, ApproovRequestMutations changes) {
            record("handleInterceptorProcessedRequest", request, changes);
            return request;
        }

        @Override
        public boolean handlePinningShouldProcessRequest(String hostname) {
            record("handlePinningShouldProcessRequest", hostname);
            return false;
        }
    }

    interface ThrowingCall {
        void run() throws ApproovException;
    }

    private static void assertDecidedBy(String hook, ThrowingCall call) {
        try {
            call.run();
            fail(hook + ": the signer decided itself");
        } catch (ApproovException e) {
            assertEquals(hook, "decided by " + hook, e.getMessage());
        }
    }

    @Test
    public void everyHookOfTheMutatorInterfaceIsForwarded() throws Exception {
        Approov.TokenFetchResult success = success();
        RecordingDecisions decisions = new RecordingDecisions();
        ApproovDefaultMessageSigning signer = new ApproovDefaultMessageSigning(decisions);
        ApproovServiceMutator.ApproovRequest request =
                new ApproovServiceMutator.ApproovRequest(HOST, -1, PATH, new Metadata());
        Set<String> hooks = new TreeSet<>();
        for (Method hook : ApproovServiceMutator.class.getDeclaredMethods()) {
            if (!hook.isDefault())
                continue;
            hooks.add(hook.getName());
            Class<?>[] types = hook.getParameterTypes();
            Object[] args = new Object[types.length];
            for (int i = 0; i < types.length; i++) {
                if (types[i] == ApproovServiceMutator.ApproovRequest.class)
                    args[i] = request;
                else if (types[i] == Approov.TokenFetchResult.class)
                    args[i] = success;
                else if (types[i] == String.class)
                    args[i] = "argument-" + i;
                else if (types[i] == ApproovRequestMutations.class)
                    args[i] = new ApproovRequestMutations();
                else
                    fail(hook.getName() + ": a parameter type the test does not know: " + types[i]);
            }
            decisions.hooks.clear();
            decisions.arguments.clear();
            try {
                signer.getClass().getMethod(hook.getName(), types).invoke(signer, args);
            } catch (InvocationTargetException e) {
                assertTrue(hook.getName() + ": " + e.getCause(), e.getCause() instanceof ApproovException);
            }
            assertEquals(hook.getName() + " is forwarded", Collections.singletonList(hook.getName()),
                    decisions.hooks);
            assertTrue(hook.getName() + " passes its arguments", Arrays.equals(args, decisions.arguments.get(0)));
        }
        assertTrue("the hooks found: " + hooks, hooks.size() >= 9);
    }

    @Test
    public void eachDecisionHookIsTheDecisionsOwn() throws Exception {
        Approov.TokenFetchResult success = success();
        RecordingDecisions decisions = new RecordingDecisions();
        ApproovDefaultMessageSigning signer = new ApproovDefaultMessageSigning(decisions);
        ApproovServiceMutator.ApproovRequest request =
                new ApproovServiceMutator.ApproovRequest(HOST, -1, PATH, new Metadata());

        // the interface default on SUCCESS is true for each of these, or no exception
        assertFalse(signer.handleInterceptorShouldProcessRequest(request));
        assertFalse(signer.handleInterceptorFetchTokenResult(success, HOST));
        assertFalse(signer.handleInterceptorHeaderSubstitutionResult(success, "X-Api-Key"));
        assertFalse(signer.handlePinningShouldProcessRequest(HOST));
        assertDecidedBy("handlePrecheckResult", () -> signer.handlePrecheckResult(success));
        assertDecidedBy("handleFetchTokenResult", () -> signer.handleFetchTokenResult(success));
        assertDecidedBy("handleFetchSecureStringResult",
                () -> signer.handleFetchSecureStringResult(success, "lookup", "the-key"));
        assertDecidedBy("handleFetchCustomJWTResult", () -> signer.handleFetchCustomJWTResult(success));
    }

    @Test
    public void theNoArgumentSignerStillMakesCloseFailureDecisions() throws Exception {
        ApproovDefaultMessageSigning plain = new ApproovDefaultMessageSigning();
        Approov.TokenFetchResult success = success();
        assertTrue(plain.handleInterceptorFetchTokenResult(success, HOST));
        plain.handlePrecheckResult(success);
        assertFalse(proceedsOnNoNetwork(plain));
    }

    // the result of the token decision of the signer for a failed fetch, true if the call proceeds
    private static boolean proceedsOnNoNetwork(ApproovDefaultMessageSigning signer) {
        try {
            return signer.handleInterceptorFetchTokenResult(noNetwork(), HOST);
        } catch (ApproovException e) {
            return false;
        }
    }

    @Test
    public void combinedMakesTheDecisionsGiven() {
        assertTrue(proceedsOnNoNetwork(ApproovDefaultMessageSigning.combined(ApproovServiceMutator.ALWAYS_PROCEED)));
        assertFalse(proceedsOnNoNetwork(ApproovDefaultMessageSigning.combined(ApproovServiceMutator.CLOSE_FAILURE)));
        assertFalse("the DEFAULT decisions", proceedsOnNoNetwork(ApproovDefaultMessageSigning.combined()));
    }

    @Test
    public void aFailedFetchThatProceedsIsSignedOverItsEmptyTokenHeader() throws Exception {
        // the install signature only, as the account key after a failed attestation is not the account's
        ApproovService.setServiceMutator(new ApproovDefaultMessageSigning(ApproovServiceMutator.ALWAYS_PROCEED)
                .setDefaultFactory(ApproovDefaultMessageSigning.generateDefaultSignatureParametersFactory()));
        AttesterProxyController.setNextAttestationDirectiveJson(
                "{\"operation\": \"fetchApproovToken\", \"response\": {\"status\": \"NO_NETWORK\"}}");
        Metadata headers = protect(-1);
        assertEquals("an empty token header", "", headers.get(TOKEN));
        String input = headers.get(SIGNATURE_INPUT);
        assertNotNull("the call is signed", input);
        assertTrue("the token header is covered: " + input, input.contains("\"approov-token\""));
        assertEquals(Collections.singletonList("install"), members(input));
        assertEquals(1, verify(headers, "https://" + HOST + PATH));
    }
}
