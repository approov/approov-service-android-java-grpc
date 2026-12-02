package io.approov.service.grpc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.test.core.app.ApplicationProvider;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLSession;

import io.grpc.Attributes;
import io.grpc.CallCredentials;
import io.grpc.CallOptions;
import io.grpc.ClientCall;
import io.grpc.Grpc;
import io.grpc.InsecureServerCredentials;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.SecurityLevel;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import io.grpc.TlsServerCredentials;
import io.grpc.okhttp.OkHttpChannelBuilder;
import io.grpc.okhttp.OkHttpServerBuilder;
import okhttp3.tls.HandshakeCertificates;
import okhttp3.tls.HeldCertificate;

/**
 * The interceptor decides at the stream, from the transport, whether a call uses TLS: only a transport with
 * the PRIVACY_AND_INTEGRITY security level and an SSL session does. The SDK URL takes the scheme of that
 * decision. The app's metadata and its own call credentials reach the server unchanged when Approov adds
 * nothing, and a call the package fails is closed with UNAVAILABLE and never reaches the server. These tests
 * run real gRPC calls to local servers, with and without TLS, and need no Approov SDK.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
@ConscryptMode(ConscryptMode.Mode.OFF)
public class PlaintextCallTest {

    private static final MethodDescriptor.Marshaller<String> MARSHALLER = new MethodDescriptor.Marshaller<String>() {
        @Override
        public InputStream stream(String value) {
            return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public String parse(InputStream stream) {
            return "";
        }
    };

    private static final MethodDescriptor<String, String> METHOD = MethodDescriptor.<String, String>newBuilder()
            .setType(MethodDescriptor.MethodType.UNARY)
            .setFullMethodName("pkg.Service/Method")
            .setRequestMarshaller(MARSHALLER)
            .setResponseMarshaller(MARSHALLER)
            .build();

    private static final Metadata.Key<String> APP_HEADER = Metadata.Key.of("x-app", Metadata.ASCII_STRING_MARSHALLER);
    private static final Metadata.Key<byte[]> APP_BINARY = Metadata.Key.of("x-app-bin", Metadata.BINARY_BYTE_MARSHALLER);
    private static final Metadata.Key<String> APP_CREDENTIAL = Metadata.Key.of("x-app-credential",
            Metadata.ASCII_STRING_MARSHALLER);
    private static final Metadata.Key<String> AUTHORIZATION = Metadata.Key.of("authorization",
            Metadata.ASCII_STRING_MARSHALLER);

    private static final HeldCertificate SERVER_CERT = new HeldCertificate.Builder()
            .commonName("localhost").addSubjectAlternativeName("localhost").build();

    // the metadata of each call the server received
    private final List<Metadata> received = Collections.synchronizedList(new ArrayList<Metadata>());

    private Server server;
    private ManagedChannel channel;

    @Before
    public void setUp() {
        ApproovService.resetForTesting();
    }

    @After
    public void tearDown() throws Exception {
        if (channel != null)
            channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        if (server != null)
            server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        ApproovService.resetForTesting();
    }

    // a service whose method records the call metadata and answers OK
    private ServerServiceDefinition recordingService() {
        return ServerServiceDefinition.builder("pkg.Service")
                .addMethod(METHOD, (ServerCall<String, String> call, Metadata headers) -> {
                    received.add(headers);
                    call.request(1);
                    return new ServerCall.Listener<String>() {
                        @Override
                        public void onHalfClose() {
                            call.sendHeaders(new Metadata());
                            call.sendMessage("");
                            call.close(Status.OK, new Metadata());
                        }
                    };
                })
                .build();
    }

    private void startPlaintext() throws Exception {
        server = OkHttpServerBuilder.forPort(0, InsecureServerCredentials.create())
                .addService(recordingService()).build().start();
        channel = OkHttpChannelBuilder.forAddress("localhost", server.getPort()).usePlaintext().build();
    }

    private void startTls() throws Exception {
        server = OkHttpServerBuilder.forPort(0, TlsServerCredentials.create(
                        new ByteArrayInputStream(SERVER_CERT.certificatePem().getBytes(StandardCharsets.US_ASCII)),
                        new ByteArrayInputStream(SERVER_CERT.privateKeyPkcs8Pem().getBytes(StandardCharsets.US_ASCII))))
                .addService(recordingService()).build().start();
        HandshakeCertificates trust = new HandshakeCertificates.Builder()
                .addTrustedCertificate(SERVER_CERT.certificate()).build();
        channel = OkHttpChannelBuilder.forAddress("localhost", server.getPort())
                .sslSocketFactory(trust.sslSocketFactory()).build();
    }

    // makes one unary call through the Approov interceptor and gives its close status
    private Status call(CallOptions callOptions, Metadata headers) throws Exception {
        ClientCall<String, String> call = new ApproovClientInterceptor(channel)
                .interceptCall(METHOD, callOptions, channel);
        CountDownLatch closed = new CountDownLatch(1);
        Status[] status = new Status[1];
        call.start(new ClientCall.Listener<String>() {
            @Override
            public void onClose(Status s, Metadata trailers) {
                status[0] = s;
                closed.countDown();
            }
        }, headers);
        call.request(1);
        call.sendMessage("request");
        call.halfClose();
        assertTrue("the call did not close", closed.await(10, TimeUnit.SECONDS));
        return status[0];
    }

    // call credentials that record whether the interceptor's TLS check passes for the real call
    private static final class TlsProbe extends CallCredentials {
        volatile Boolean tls;

        @Override
        public void applyRequestMetadata(RequestInfo requestInfo, Executor appExecutor, MetadataApplier applier) {
            tls = ApproovClientInterceptor.isTls(requestInfo);
            Metadata metadata = new Metadata();
            metadata.put(APP_CREDENTIAL, "credential-value");
            applier.apply(metadata);
        }
    }

    // request information for a transport with the given security level and SSL session
    private static CallCredentials.RequestInfo requestInfo(SecurityLevel level, SSLSession session) {
        Attributes.Builder attrs = Attributes.newBuilder();
        if (session != null)
            attrs.set(Grpc.TRANSPORT_ATTR_SSL_SESSION, session);
        Attributes transportAttrs = attrs.build();
        return new CallCredentials.RequestInfo() {
            @Override
            public MethodDescriptor<?, ?> getMethodDescriptor() {
                return METHOD;
            }

            @Override
            public SecurityLevel getSecurityLevel() {
                return level;
            }

            @Override
            public String getAuthority() {
                return "grpc.example.com";
            }

            @Override
            public Attributes getTransportAttrs() {
                return transportAttrs;
            }
        };
    }

    @Test
    public void onlyFullSecurityWithAnSslSessionIsTls() {
        SSLSession session = PinningTestSupport.presenting(SERVER_CERT);
        assertTrue(ApproovClientInterceptor.isTls(requestInfo(SecurityLevel.PRIVACY_AND_INTEGRITY, session)));
        assertFalse(ApproovClientInterceptor.isTls(requestInfo(SecurityLevel.PRIVACY_AND_INTEGRITY, null)));
        assertFalse(ApproovClientInterceptor.isTls(requestInfo(SecurityLevel.INTEGRITY, session)));
        assertFalse(ApproovClientInterceptor.isTls(requestInfo(SecurityLevel.NONE, session)));
        assertFalse(ApproovClientInterceptor.isTls(requestInfo(SecurityLevel.NONE, null)));
    }

    @Test
    public void theSdkUrlHasTheSchemeOfTheCall() {
        assertEquals("https://grpc.example.com", ApproovService.tokenFetchURL("grpc.example.com", -1, true));
        assertEquals("https://grpc.example.com", ApproovService.tokenFetchURL("grpc.example.com", 443, true));
        assertEquals("https://grpc.example.com:8443", ApproovService.tokenFetchURL("grpc.example.com", 8443, true));
        assertEquals("https://grpc.example.com:80", ApproovService.tokenFetchURL("grpc.example.com", 80, true));
        assertEquals("http://grpc.example.com", ApproovService.tokenFetchURL("grpc.example.com", -1, false));
        assertEquals("http://grpc.example.com", ApproovService.tokenFetchURL("grpc.example.com", 80, false));
        assertEquals("http://grpc.example.com:443", ApproovService.tokenFetchURL("grpc.example.com", 443, false));
        assertEquals("https://[::1]:8443", ApproovService.tokenFetchURL("[::1]", 8443, true));
    }

    @Test
    public void aPlaintextTransportIsNotTls() throws Exception {
        startPlaintext();
        ApproovService.initialize(ApplicationProvider.getApplicationContext(), "");
        TlsProbe probe = new TlsProbe();
        assertEquals(Status.Code.OK, call(CallOptions.DEFAULT.withCallCredentials(probe), new Metadata()).getCode());
        assertEquals(Boolean.FALSE, probe.tls);
    }

    @Test
    public void aTlsTransportIsTls() throws Exception {
        startTls();
        ApproovService.initialize(ApplicationProvider.getApplicationContext(), "");
        TlsProbe probe = new TlsProbe();
        assertEquals(Status.Code.OK, call(CallOptions.DEFAULT.withCallCredentials(probe), new Metadata()).getCode());
        assertEquals(Boolean.TRUE, probe.tls);
    }

    @Test
    public void theAppMetadataAndCredentialsReachTheServerOnce() throws Exception {
        startPlaintext();
        ApproovService.initialize(ApplicationProvider.getApplicationContext(), "");
        Metadata headers = new Metadata();
        headers.put(APP_HEADER, "one");
        headers.put(APP_HEADER, "two");
        headers.put(APP_BINARY, new byte[]{1, 2, 3});
        Status status = call(CallOptions.DEFAULT.withCallCredentials(new TlsProbe()), headers);
        assertEquals(String.valueOf(status), Status.Code.OK, status.getCode());
        assertEquals(1, received.size());
        Metadata got = received.get(0);
        List<String> values = new ArrayList<>();
        for (String value : got.getAll(APP_HEADER))
            values.add(value);
        assertEquals(java.util.Arrays.asList("one", "two"), values);
        assertEquals(java.util.Arrays.toString(new byte[]{1, 2, 3}), java.util.Arrays.toString(got.get(APP_BINARY)));
        assertEquals("credential-value", got.get(APP_CREDENTIAL));
    }

    // call credentials that add one authorization value
    private static final class AuthorizationCredentials extends CallCredentials {
        @Override
        public void applyRequestMetadata(RequestInfo requestInfo, Executor appExecutor, MetadataApplier applier) {
            Metadata metadata = new Metadata();
            metadata.put(AUTHORIZATION, "from-credentials");
            applier.apply(metadata);
        }
    }

    // the values of the authorization header that the server received on the last call
    private List<String> receivedAuthorization() {
        List<String> values = new ArrayList<>();
        for (String value : received.get(received.size() - 1).getAll(AUTHORIZATION))
            values.add(value);
        return values;
    }

    @Test
    public void aRepeatedHeaderKeepsTheGrpcOrderOfStartMetadataThenCredentials() throws Exception {
        startPlaintext();
        CallOptions options = CallOptions.DEFAULT.withCallCredentials(new AuthorizationCredentials());

        // the order gRPC itself gives, without the interceptor
        ClientCall<String, String> plain = channel.newCall(METHOD, options);
        CountDownLatch closed = new CountDownLatch(1);
        Metadata headers = new Metadata();
        headers.put(AUTHORIZATION, "from-start");
        plain.start(new ClientCall.Listener<String>() {
            @Override
            public void onClose(Status s, Metadata trailers) {
                closed.countDown();
            }
        }, headers);
        plain.request(1);
        plain.sendMessage("request");
        plain.halfClose();
        assertTrue(closed.await(10, TimeUnit.SECONDS));
        List<String> grpcOrder = receivedAuthorization();
        assertEquals(java.util.Arrays.asList("from-start", "from-credentials"), grpcOrder);

        // the same order through the interceptor, so a server that reads the last value gets the fresh one
        ApproovService.initialize(ApplicationProvider.getApplicationContext(), "");
        Metadata approovHeaders = new Metadata();
        approovHeaders.put(AUTHORIZATION, "from-start");
        assertEquals(Status.Code.OK, call(options, approovHeaders).getCode());
        assertEquals(grpcOrder, receivedAuthorization());
    }

    @Test
    public void aCallBeforeInitializeReachesTheServerUntouched() throws Exception {
        startPlaintext();
        // spec 5.7(f): not initialized, so the call goes out without Approov processing
        Metadata headers = new Metadata();
        headers.put(APP_HEADER, "one");
        Status status = call(CallOptions.DEFAULT, headers);
        assertEquals(String.valueOf(status), Status.Code.OK, status.getCode());
        assertEquals(1, received.size());
        assertEquals("one", received.get(0).get(APP_HEADER));
        assertNull(received.get(0).get(Metadata.Key.of("approov-token", Metadata.ASCII_STRING_MARSHALLER)));
    }
}
