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
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.util.Log;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLog;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import io.approov.util.grpc.sig.SignatureBaseBuilder;
import io.approov.util.grpc.sig.SignatureParameters;
import io.grpc.Metadata;

/**
 * The gRPC message signer without the Approov SDK: the signed URI and authority of a call, the signatures a
 * factory selects, the host factory a call uses, the decisions of combined signers, the configuration errors
 * that fail a call, and the once per process error when no signature can be produced. The signatures
 * themselves come from the SDK, so the signed calls are tested with the mini SDK.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class MessageSigningTest {
    private static final String HOST = "api.example.com";
    private static final String PATH = "/package.Service/Method";

    private static final Metadata.Key<String> TOKEN = Metadata.Key.of("Approov-Token", Metadata.ASCII_STRING_MARSHALLER);
    private static final Metadata.Key<String> SIGNATURE = Metadata.Key.of("Signature", Metadata.ASCII_STRING_MARSHALLER);
    private static final Metadata.Key<String> SIGNATURE_INPUT =
            Metadata.Key.of("Signature-Input", Metadata.ASCII_STRING_MARSHALLER);

    @Before
    public void setUp() {
        ApproovService.resetForTesting();
        ApproovLog.setLevel(ApproovLogLevel.DEBUG);
        ApproovDefaultMessageSigning.resetMissingSignatureLogsForTesting();
        ShadowLog.reset();
    }

    @After
    public void tearDown() {
        ApproovService.resetForTesting();
        ApproovDefaultMessageSigning.resetMissingSignatureLogsForTesting();
        ShadowLog.reset();
    }

    // a call to the host and port that carries the token header
    private static ApproovServiceMutator.ApproovRequest call(String host, int port) {
        Metadata headers = new Metadata();
        headers.put(TOKEN, "token");
        return new ApproovServiceMutator.ApproovRequest(host, port, PATH, headers);
    }

    // the protection that put the token header on a call
    private static ApproovRequestMutations tokenAdded() {
        ApproovRequestMutations changes = new ApproovRequestMutations();
        changes.setTokenHeaderKey("Approov-Token");
        return changes;
    }

    private static ApproovDefaultMessageSigning.ApproovGRPCComponentProvider provider(String host, int port) {
        return new ApproovDefaultMessageSigning.ApproovGRPCComponentProvider(call(host, port));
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

    // a factory that records each call it is asked to sign and signs none
    static final class RecordingFactory extends ApproovDefaultMessageSigning.SignatureParametersFactory {
        final List<String> authorities = new ArrayList<>();

        @Override
        protected SignatureParameters buildSignatureParameters(
                ApproovDefaultMessageSigning.ApproovGRPCComponentProvider provider, ApproovRequestMutations changes) {
            authorities.add(provider.getAuthority());
            return null;
        }
    }

    @Test
    public void theDefaultPortIsLeftOutOfTheSignedUri() {
        for (int port : new int[] {-1, 443}) {
            ApproovDefaultMessageSigning.ApproovGRPCComponentProvider provider = provider(HOST, port);
            assertEquals("port " + port, "https://api.example.com/package.Service/Method", provider.getTargetUri());
            assertEquals("port " + port, "api.example.com", provider.getAuthority());
        }
    }

    @Test
    public void anotherPortIsKeptInTheSignedUri() {
        ApproovDefaultMessageSigning.ApproovGRPCComponentProvider provider = provider(HOST, 8443);
        assertEquals("https://api.example.com:8443/package.Service/Method", provider.getTargetUri());
        assertEquals("api.example.com:8443", provider.getAuthority());
    }

    @Test
    public void theHostIsSignedInLowercase() {
        ApproovDefaultMessageSigning.ApproovGRPCComponentProvider provider = provider("API.Example.COM", 8443);
        assertEquals("https://api.example.com:8443/package.Service/Method", provider.getTargetUri());
        assertEquals("api.example.com:8443", provider.getAuthority());
    }

    @Test
    public void anIpv6HostKeepsItsBrackets() {
        assertEquals("https://[::1]:8443/package.Service/Method", provider("[::1]", 8443).getTargetUri());
        assertEquals("[::1]", provider("[::1]", 443).getAuthority());
    }

    @Test
    public void aCallHasNoQuery() {
        ApproovDefaultMessageSigning.ApproovGRPCComponentProvider provider = provider(HOST, -1);
        assertEquals("POST", provider.getMethod());
        assertEquals("https", provider.getScheme());
        assertEquals(PATH, provider.getPath());
        assertEquals(PATH, provider.getRequestTarget());
        assertEquals("?", provider.getQuery());
        try {
            provider.getQueryParam("a");
            fail("a gRPC call has no query parameter");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("a"));
        }
    }

    @Test
    public void aNewFactoryProducesTheInstallSignatureOnly() {
        assertEquals(Collections.singletonList(ApproovDefaultMessageSigning.ALG_ES256),
                new ApproovDefaultMessageSigning.SignatureParametersFactory().getAlgs());
        assertEquals(Collections.singletonList(ApproovDefaultMessageSigning.ALG_ES256),
                ApproovDefaultMessageSigning.generateDefaultSignatureParametersFactory().getAlgs());
    }

    @Test
    public void theFactorySelectsTheSignatures() {
        ApproovDefaultMessageSigning.SignatureParametersFactory factory =
                ApproovDefaultMessageSigning.generateDefaultSignatureParametersFactory();
        assertEquals(Collections.singletonList(ApproovDefaultMessageSigning.ALG_HS256),
                factory.setUseAccountMessageSigning().getAlgs());
        assertEquals(Arrays.asList(ApproovDefaultMessageSigning.ALG_ES256, ApproovDefaultMessageSigning.ALG_HS256),
                factory.setUseInstallAndAccountMessageSigning().getAlgs());
        assertEquals(Collections.singletonList(ApproovDefaultMessageSigning.ALG_ES256),
                factory.setUseInstallMessageSigning().getAlgs());
    }

    @Test
    public void aSubclassThatSetsTheAccountFieldProducesBothSignatures() {
        ApproovDefaultMessageSigning.SignatureParametersFactory factory =
                new ApproovDefaultMessageSigning.SignatureParametersFactory() {
                    {
                        useAccountMessageSigning = true;
                    }
                };
        assertEquals(Arrays.asList(ApproovDefaultMessageSigning.ALG_ES256, ApproovDefaultMessageSigning.ALG_HS256),
                factory.getAlgs());
    }

    @Test
    public void aFactoryWithNoSignatureEnabledHasNoAlgorithm() {
        ApproovDefaultMessageSigning.SignatureParametersFactory factory =
                new ApproovDefaultMessageSigning.SignatureParametersFactory() {
                    {
                        useInstallMessageSigning = false;
                    }
                };
        try {
            factory.getAlgs();
            fail("no algorithm is enabled");
        } catch (IllegalStateException e) {
            // expected
        }
    }

    @Test
    public void createdAndExpiresAreTheSigningTime() {
        // before initialize the signing time is the device clock
        long before = System.currentTimeMillis() / 1000;
        SignatureParameters params = ApproovDefaultMessageSigning.generateDefaultSignatureParametersFactory()
                .buildSignatureParameters(provider(HOST, -1), tokenAdded());
        long after = System.currentTimeMillis() / 1000;
        assertTrue("created " + params.getCreated(), (params.getCreated() >= before) && (params.getCreated() <= after));
        assertEquals(Long.valueOf(params.getCreated() + 15), params.getExpires());
        assertNull("one signature per configured algorithm", params.getAlg());
    }

    @Test
    public void theDefaultFactoryCoversTheCallAndItsToken() {
        ApproovServiceMutator.ApproovRequest request = call(HOST, -1);
        request.getHeaders().put(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER), "Bearer x");
        ApproovRequestMutations changes = tokenAdded();
        changes.setTraceIDHeaderKey("Approov-TraceID");
        request.getHeaders().put(Metadata.Key.of("Approov-TraceID", Metadata.ASCII_STRING_MARSHALLER), "trace");
        ApproovDefaultMessageSigning.ApproovGRPCComponentProvider provider =
                new ApproovDefaultMessageSigning.ApproovGRPCComponentProvider(request);
        SignatureParameters params = ApproovDefaultMessageSigning.generateDefaultSignatureParametersFactory()
                .buildSignatureParameters(provider, changes);
        String input = params.toComponentValue().serialize();
        assertTrue(input, input.startsWith(
                "(\"@method\" \"@target-uri\" \"approov-token\" \"approov-traceid\" \"authorization\");created="));
        String base = new SignatureBaseBuilder(params, provider).createSignatureBase();
        assertTrue(base, base.startsWith("\"@method\": POST\n"
                + "\"@target-uri\": https://api.example.com/package.Service/Method\n"
                + "\"approov-token\": token\n"
                + "\"approov-traceid\": trace\n"
                + "\"authorization\": Bearer x\n"));
    }

    @Test
    public void aTokenHeaderNamedAuthorizationIsCoveredOnce() {
        Metadata headers = new Metadata();
        headers.put(Metadata.Key.of("Authorization", Metadata.ASCII_STRING_MARSHALLER), "token");
        ApproovRequestMutations changes = new ApproovRequestMutations();
        changes.setTokenHeaderKey("Authorization");
        SignatureParameters params = ApproovDefaultMessageSigning.generateDefaultSignatureParametersFactory()
                .buildSignatureParameters(new ApproovDefaultMessageSigning.ApproovGRPCComponentProvider(
                        new ApproovServiceMutator.ApproovRequest(HOST, -1, PATH, headers)), changes);
        String input = params.toComponentValue().serialize();
        assertTrue(input, input.startsWith("(\"@method\" \"@target-uri\" \"authorization\");"));
    }

    @Test
    public void anEmptyTokenHeaderIsCovered() {
        ApproovServiceMutator.ApproovRequest request = call(HOST, -1);
        request.getHeaders().removeAll(TOKEN);
        request.getHeaders().put(TOKEN, "");
        ApproovDefaultMessageSigning.ApproovGRPCComponentProvider provider =
                new ApproovDefaultMessageSigning.ApproovGRPCComponentProvider(request);
        SignatureParameters params = ApproovDefaultMessageSigning.generateDefaultSignatureParametersFactory()
                .buildSignatureParameters(provider, tokenAdded());
        String base = new SignatureBaseBuilder(params, provider).createSignatureBase();
        assertTrue(base, base.contains("\n\"approov-token\": \n"));
    }

    @Test
    public void combinedRejectsNullDecisions() {
        try {
            ApproovDefaultMessageSigning.combined(null);
            fail("null decisions must be rejected");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("decisions"));
        }
    }

    @Test
    public void combinedReturnsANewSignerEachTime() {
        assertNotSame(ApproovDefaultMessageSigning.combined(), ApproovDefaultMessageSigning.combined());
        assertNotSame(ApproovDefaultMessageSigning.combined(ApproovServiceMutator.ALWAYS_PROCEED),
                ApproovDefaultMessageSigning.combined(ApproovServiceMutator.ALWAYS_PROCEED));
    }

    @Test
    public void combinedSignsWithBothSignatures() {
        assertEquals(Arrays.asList(ApproovDefaultMessageSigning.ALG_ES256, ApproovDefaultMessageSigning.ALG_HS256),
                ApproovDefaultMessageSigning.combined().defaultFactory.getAlgs());
        assertEquals(Arrays.asList(ApproovDefaultMessageSigning.ALG_ES256, ApproovDefaultMessageSigning.ALG_HS256),
                ApproovDefaultMessageSigning.combined(ApproovServiceMutator.ALWAYS_PROCEED).defaultFactory.getAlgs());
    }

    @Test
    public void theSignerNamesItsDecisions() {
        assertEquals("ApproovDefaultMessageSigning", new ApproovDefaultMessageSigning().toString());
        assertEquals("ApproovDefaultMessageSigning(ApproovServiceMutator.ALWAYS_PROCEED)",
                ApproovDefaultMessageSigning.combined(ApproovServiceMutator.ALWAYS_PROCEED).toString());
        assertEquals("ApproovDefaultMessageSigning(ApproovServiceMutator.CLOSE_FAILURE)",
                ApproovDefaultMessageSigning.combined().toString());
    }

    @Test
    public void thePlainSignerMakesTheDefaultDecisions() throws Exception {
        ApproovDefaultMessageSigning plain = new ApproovDefaultMessageSigning();
        assertTrue(plain.handleInterceptorShouldProcessRequest(call(HOST, -1)));
        assertTrue(plain.handlePinningShouldProcessRequest(HOST));
    }

    // decisions that record each hook they are asked and decide the opposite of the interface default
    static final class RecordingDecisions implements ApproovServiceMutator {
        final List<String> hooks = new ArrayList<>();
        final List<Object> arguments = new ArrayList<>();
        ApproovRequest processedResult;

        @Override
        public boolean handleInterceptorShouldProcessRequest(ApproovRequest request) {
            hooks.add("handleInterceptorShouldProcessRequest");
            arguments.add(request);
            return false;
        }

        @Override
        public boolean handlePinningShouldProcessRequest(String hostname) {
            hooks.add("handlePinningShouldProcessRequest");
            arguments.add(hostname);
            return false;
        }

        @Override
        public ApproovRequest handleInterceptorProcessedRequest(ApproovRequest request, ApproovRequestMutations changes) {
            hooks.add("handleInterceptorProcessedRequest");
            arguments.add(request);
            request.getHeaders().put(Metadata.Key.of("x-decided", Metadata.ASCII_STRING_MARSHALLER), "yes");
            return processedResult;
        }
    }

    @Test
    public void theDecisionHooksAreTheDecisionsOwn() throws Exception {
        RecordingDecisions decisions = new RecordingDecisions();
        ApproovDefaultMessageSigning signer = new ApproovDefaultMessageSigning(decisions);
        ApproovServiceMutator.ApproovRequest request = call(HOST, -1);
        assertFalse(signer.handleInterceptorShouldProcessRequest(request));
        assertFalse(signer.handlePinningShouldProcessRequest(HOST));
        assertEquals(Arrays.asList("handleInterceptorShouldProcessRequest", "handlePinningShouldProcessRequest"),
                decisions.hooks);
        assertSame(request, decisions.arguments.get(0));
        assertEquals(HOST, decisions.arguments.get(1));
    }

    @Test
    public void theProcessedRequestHookOfTheDecisionsRunsFirst() throws Exception {
        RecordingDecisions decisions = new RecordingDecisions();
        ApproovDefaultMessageSigning signer = new ApproovDefaultMessageSigning(decisions);
        ApproovServiceMutator.ApproovRequest request = call(HOST, -1);
        ApproovServiceMutator.ApproovRequest other = call(HOST, -1);
        decisions.processedResult = other;

        // a call without a token header is not signed, so the processed request is the decisions' own
        assertSame(other, signer.handleInterceptorProcessedRequest(request, new ApproovRequestMutations()));
        assertSame(request, decisions.arguments.get(0));
        assertEquals("yes", request.getHeaders().get(Metadata.Key.of("x-decided", Metadata.ASCII_STRING_MARSHALLER)));

        // the metadata is changed in place, so a null result still leaves the call to be signed
        decisions.processedResult = null;
        assertSame(request, signer.handleInterceptorProcessedRequest(request, new ApproovRequestMutations()));
        assertEquals(Arrays.asList("handleInterceptorProcessedRequest", "handleInterceptorProcessedRequest"),
                decisions.hooks);
    }

    @Test
    public void aCallWithoutTheTokenHeaderIsNotSigned() throws Exception {
        ApproovServiceMutator.ApproovRequest request = call(HOST, -1);
        assertSame(request, ApproovDefaultMessageSigning.combined()
                .handleInterceptorProcessedRequest(request, new ApproovRequestMutations()));
        assertNull(request.getHeaders().get(SIGNATURE));
        assertNull(request.getHeaders().get(SIGNATURE_INPUT));
        assertEquals(Collections.emptyList(), levels(""));
    }

    @Test
    public void anUnsupportedAlgorithmFailsTheCall() {
        ApproovDefaultMessageSigning.SignatureParametersFactory factory =
                new ApproovDefaultMessageSigning.SignatureParametersFactory() {
                    @Override
                    public List<String> getAlgs() {
                        return Collections.singletonList("rsa-v1_5-sha256");
                    }
                }.setAddApproovTokenHeader(true);
        ApproovDefaultMessageSigning signer = new ApproovDefaultMessageSigning().setDefaultFactory(factory);
        try {
            signer.handleInterceptorProcessedRequest(call(HOST, -1), tokenAdded());
            fail("an unsupported algorithm must fail the call");
        } catch (ApproovException e) {
            assertTrue(e.getMessage(),
                    e.getMessage().contains("Message signing: Unsupported algorithm identifier: rsa-v1_5-sha256"));
            assertNull("not wrapped", e.getCause());
        }
    }

    @Test
    public void aRequiredBodyDigestFailsTheCall() {
        ApproovDefaultMessageSigning signer = new ApproovDefaultMessageSigning().setDefaultFactory(
                ApproovDefaultMessageSigning.generateDefaultSignatureParametersFactory()
                        .setBodyDigestConfig(ApproovDefaultMessageSigning.DIGEST_SHA256, true));
        ApproovServiceMutator.ApproovRequest request = call(HOST, -1);
        try {
            signer.handleInterceptorProcessedRequest(request, tokenAdded());
            fail("a required body digest must fail the call");
        } catch (ApproovException e) {
            assertEquals("Message signing: required body digest not generated", e.getMessage());
            assertSame(ApproovException.class, e.getClass());
            assertTrue("cause " + e.getCause(),
                    e.getCause() instanceof ApproovDefaultMessageSigning.RequiredBodyDigestException);
        }
        assertNull(request.getHeaders().get(SIGNATURE));
    }

    @Test
    public void anOptionalBodyDigestDoesNotFailTheCall() throws Exception {
        ApproovDefaultMessageSigning signer = new ApproovDefaultMessageSigning().setDefaultFactory(
                ApproovDefaultMessageSigning.generateDefaultSignatureParametersFactory()
                        .setBodyDigestConfig(ApproovDefaultMessageSigning.DIGEST_SHA256, false));
        ApproovServiceMutator.ApproovRequest request = call(HOST, -1);
        assertSame(request, signer.handleInterceptorProcessedRequest(request, tokenAdded()));
    }

    @Test
    public void aFailingFactoryLeavesTheCallUnsigned() throws Exception {
        ApproovDefaultMessageSigning.SignatureParametersFactory factory =
                new ApproovDefaultMessageSigning.SignatureParametersFactory() {
                    @Override
                    protected SignatureParameters buildSignatureParameters(
                            ApproovDefaultMessageSigning.ApproovGRPCComponentProvider provider,
                            ApproovRequestMutations changes) {
                        throw new IllegalStateException("factory failure");
                    }
                };
        ApproovServiceMutator.ApproovRequest request = call(HOST, -1);
        assertSame(request, new ApproovDefaultMessageSigning().setDefaultFactory(factory)
                .handleInterceptorProcessedRequest(request, tokenAdded()));
        assertNull(request.getHeaders().get(SIGNATURE));
        assertEquals(Collections.singletonList(Log.ERROR), levels("failed to build signature parameters"));
    }

    @Test
    public void noSignatureLeavesTheCallUnsignedWithAnErrorOnceThenDebug() throws Exception {
        // without the SDK neither signature is available
        ApproovServiceMutator.ApproovRequest request = call(HOST, -1);
        assertSame(request, ApproovDefaultMessageSigning.combined().handleInterceptorProcessedRequest(request, tokenAdded()));
        assertNull(request.getHeaders().get(SIGNATURE));
        assertNull(request.getHeaders().get(SIGNATURE_INPUT));
        assertEquals("token", request.getHeaders().get(TOKEN));
        List<ShadowLog.LogItem> logs = new ArrayList<>(ShadowLog.getLogs());
        assertEquals(Collections.singletonList(Log.ERROR), levels("no signature produced"));
        boolean reasons = false;
        for (ShadowLog.LogItem item : logs) {
            if (item.msg.contains("install signature unavailable") && item.msg.contains("account signature unavailable"))
                reasons = true;
        }
        assertTrue("the reasons are logged", reasons);

        ApproovDefaultMessageSigning.combined().handleInterceptorProcessedRequest(call(HOST, -1), tokenAdded());
        assertEquals(Collections.singletonList(Log.DEBUG), levels("no signature produced"));

        ApproovDefaultMessageSigning.resetMissingSignatureLogsForTesting();
        ApproovDefaultMessageSigning.combined().handleInterceptorProcessedRequest(call(HOST, -1), tokenAdded());
        assertEquals(Collections.singletonList(Log.ERROR), levels("no signature produced"));
    }

    @Test
    public void theHostFactoryIsChosenByHostAndPort() throws Exception {
        RecordingFactory hostFactory = new RecordingFactory();
        RecordingFactory portFactory = new RecordingFactory();
        RecordingFactory defaultFactory = new RecordingFactory();
        ApproovDefaultMessageSigning signer = new ApproovDefaultMessageSigning()
                .setDefaultFactory(defaultFactory)
                .putHostFactory("API.Example.COM", hostFactory)
                .putHostFactory("api.example.com:8443", portFactory);
        for (int port : new int[] {-1, 443, 8443, 9000})
            signer.handleInterceptorProcessedRequest(call(HOST, port), tokenAdded());
        signer.handleInterceptorProcessedRequest(call("Api.Example.Com.", -1), tokenAdded());
        signer.handleInterceptorProcessedRequest(call("other.example.com", -1), tokenAdded());
        assertEquals(Arrays.asList("api.example.com", "api.example.com", "api.example.com:9000", "api.example.com."),
                hostFactory.authorities);
        assertEquals(Collections.singletonList("api.example.com:8443"), portFactory.authorities);
        assertEquals(Collections.singletonList("other.example.com"), defaultFactory.authorities);
    }

    @Test
    public void theDefaultPortOfAHostFactoryIsTheHostItself() throws Exception {
        RecordingFactory first = new RecordingFactory();
        RecordingFactory second = new RecordingFactory();
        RecordingFactory defaultFactory = new RecordingFactory();
        ApproovDefaultMessageSigning signer = new ApproovDefaultMessageSigning()
                .setDefaultFactory(defaultFactory)
                .putHostFactory("api.example.com", first)
                .putHostFactory("api.example.com:443", second);
        signer.handleInterceptorProcessedRequest(call(HOST, 443), tokenAdded());
        assertEquals("the same host factory, replaced", Collections.emptyList(), first.authorities);
        assertEquals(Collections.singletonList("api.example.com"), second.authorities);

        // a null factory removes the host factory
        signer.putHostFactory("API.EXAMPLE.COM", null);
        signer.handleInterceptorProcessedRequest(call(HOST, -1), tokenAdded());
        assertEquals(Collections.singletonList("api.example.com"), defaultFactory.authorities);
        try {
            signer.putHostFactory(null, first);
            fail("a null host name must be rejected");
        } catch (IllegalArgumentException e) {
            // expected
        }
    }
}
