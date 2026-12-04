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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.criticalblue.approovsdk.Approov;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.SSLSession;

import io.grpc.Attributes;
import io.grpc.CallCredentials;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.Grpc;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.SecurityLevel;
import io.grpc.Status;
import okhttp3.tls.HeldCertificate;

/**
 * The Approov processing of a call sees the metadata that the app's own call credentials add, after the
 * metadata the app gave to start, as gRPC orders them. So a binding header, a secure string placeholder or
 * an Authorization header that the app credentials add is bound, substituted or signed, and a repeated
 * header keeps the gRPC order. A failure of the app credentials fails the call before any token fetch.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class AppCallCredentials370Test extends RequestPathTestBase {

    private static final MethodDescriptor.Marshaller<String> MARSHALLER = new MethodDescriptor.Marshaller<String>() {
        @Override
        public InputStream stream(String value) {
            return new ByteArrayInputStream(new byte[0]);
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

    private static final HeldCertificate SERVER_CERT = new HeldCertificate.Builder()
            .commonName(HOST).addSubjectAlternativeName(HOST).build();

    private static final String SECURE_KEY = "ph-app-credentials";

    // a call that does nothing
    private static final class NullCall extends ClientCall<String, String> {
        @Override
        public void start(Listener<String> responseListener, Metadata headers) {
        }

        @Override
        public void request(int numMessages) {
        }

        @Override
        public void cancel(String message, Throwable cause) {
        }

        @Override
        public void halfClose() {
        }

        @Override
        public void sendMessage(String message) {
        }
    }

    // a channel to HOST that keeps the call options of the call it creates
    private static final class RecordingChannel extends Channel {
        CallOptions callOptions;

        @Override
        @SuppressWarnings("unchecked")
        public <ReqT, RespT> ClientCall<ReqT, RespT> newCall(MethodDescriptor<ReqT, RespT> method,
                CallOptions callOptions) {
            this.callOptions = callOptions;
            return (ClientCall<ReqT, RespT>) new NullCall();
        }

        @Override
        public String authority() {
            return HOST + ":443";
        }
    }

    // an applier that keeps what the call credentials did
    private static final class RecordingApplier extends CallCredentials.MetadataApplier {
        final CountDownLatch done = new CountDownLatch(1);
        volatile Metadata applied;
        volatile Status failure;
        volatile int calls;

        @Override
        public void apply(Metadata headers) {
            applied = headers;
            calls++;
            done.countDown();
        }

        @Override
        public void fail(Status status) {
            failure = status;
            calls++;
            done.countDown();
        }
    }

    // app call credentials that add one header value, at once or later from another thread, or fail
    private static final class AppCredentials extends CallCredentials {
        final String name;
        final String value;
        final Status failure;
        final boolean later;

        AppCredentials(String name, String value, Status failure, boolean later) {
            this.name = name;
            this.value = value;
            this.failure = failure;
            this.later = later;
        }

        @Override
        public void applyRequestMetadata(RequestInfo requestInfo, Executor appExecutor, MetadataApplier applier) {
            Runnable answer = () -> {
                if (failure != null) {
                    applier.fail(failure);
                    return;
                }
                Metadata metadata = new Metadata();
                metadata.put(key(name), value);
                applier.apply(metadata);
            };
            if (later) {
                new Thread(() -> {
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    answer.run();
                }).start();
            } else {
                answer.run();
            }
        }
    }

    // request information for a TLS transport to HOST
    private static CallCredentials.RequestInfo tlsRequest() {
        SSLSession session = PinningTestSupport.presenting(SERVER_CERT);
        Attributes attrs = Attributes.newBuilder().set(Grpc.TRANSPORT_ATTR_SSL_SESSION, session).build();
        return new CallCredentials.RequestInfo() {
            @Override
            public MethodDescriptor<?, ?> getMethodDescriptor() {
                return METHOD;
            }

            @Override
            public SecurityLevel getSecurityLevel() {
                return SecurityLevel.PRIVACY_AND_INTEGRITY;
            }

            @Override
            public String getAuthority() {
                return HOST + ":443";
            }

            @Override
            public Attributes getTransportAttrs() {
                return attrs;
            }
        };
    }

    // starts one call through the interceptor with the given app credentials and start metadata, then applies
    // the call credentials as the transport does for one attempt
    private static RecordingApplier attempt(CallCredentials appCredentials, Metadata start) throws Exception {
        RecordingChannel channel = new RecordingChannel();
        CallOptions options = (appCredentials == null) ? CallOptions.DEFAULT
                : CallOptions.DEFAULT.withCallCredentials(appCredentials);
        ClientCall<String, String> call = new ApproovClientInterceptor(channel).interceptCall(METHOD, options, channel);
        call.start(new ClientCall.Listener<String>() {
        }, start);
        CallCredentials credentials = channel.callOptions.getCredentials();
        assertNotNull(credentials);
        RecordingApplier applier = new RecordingApplier();
        credentials.applyRequestMetadata(tlsRequest(), Runnable::run, applier);
        assertTrue("the call credentials did not finish", applier.done.await(5, TimeUnit.SECONDS));
        return applier;
    }

    private static List<String> all(Metadata metadata, String name) {
        List<String> values = new ArrayList<>();
        Iterable<String> got = metadata.getAll(key(name));
        if (got != null) {
            for (String value : got)
                values.add(value);
        }
        return values;
    }

    private static Metadata start(String name, String value) {
        Metadata metadata = new Metadata();
        metadata.put(key(name), value);
        return metadata;
    }

    @Test
    public void everyAttemptIsDecidedByTheMutatorInstalledWhenTheCallStarted() throws Exception {
        startProtected();
        RecordingChannel channel = new RecordingChannel();
        ClientCall<String, String> call =
                new ApproovClientInterceptor(channel).interceptCall(METHOD, CallOptions.DEFAULT, channel);
        call.start(new ClientCall.Listener<String>() {
        }, new Metadata());
        CallCredentials credentials = channel.callOptions.getCredentials();

        // a mutator installed while the call is in flight excludes every call
        ApproovService.setServiceMutator(new ApproovServiceMutator() {
            @Override
            public boolean handleInterceptorShouldProcessRequest(ApproovRequest request) {
                return false;
            }
        });

        // each attempt of the call is still decided by the mutator it started with, so it is protected
        for (int attempt = 0; attempt < 2; attempt++) {
            RecordingApplier applier = new RecordingApplier();
            credentials.applyRequestMetadata(tlsRequest(), Runnable::run, applier);
            assertTrue("the call credentials did not finish", applier.done.await(5, TimeUnit.SECONDS));
            assertNull(String.valueOf(applier.failure), applier.failure);
            assertNotNull("attempt " + attempt + " is protected", header(applier.applied, "Approov-Token"));
        }

        // a new call is decided by the new mutator
        RecordingApplier next = attempt(null, new Metadata());
        assertNull("a new call is excluded", header(next.applied, "Approov-Token"));
    }

    @Test
    public void theStartMetadataComesBeforeTheCredentialMetadata() throws Exception {
        startProtected();
        RecordingApplier applier = attempt(new AppCredentials("authorization", "from-credentials", null, false),
                start("authorization", "from-start"));
        assertNull(String.valueOf(applier.failure), applier.failure);
        // gRPC sends the start metadata first and the call credential metadata after it, so the last value
        // is the one from the credentials
        assertEquals(Arrays.asList("from-start", "from-credentials"), all(applier.applied, "authorization"));
        assertNotNull("the call is protected", header(applier.applied, "Approov-Token"));
    }

    @Test
    public void aBindingValueFromTheAppCredentialsIsBound() throws Exception {
        startProtected();
        List<String> bound = Collections.synchronizedList(new ArrayList<String>());
        sdk = RecordingSdk.install(new RecordingSdk() {
            @Override
            public void setDataHashInToken(String data) {
                calls.add("setDataHashInToken");
                bound.add(data);
            }

            @Override
            public Approov.TokenFetchResult fetchApproovTokenAndWait(String url) {
                calls.add("fetchApproovTokenAndWait:" + url);
                return result(Approov.TokenFetchStatus.SUCCESS, "token", "");
            }
        });
        ApproovService.setBindingHeader("authorization");
        RecordingApplier applier = attempt(new AppCredentials("authorization", "Bearer from-credentials", null, false),
                new Metadata());
        assertNull(String.valueOf(applier.failure), applier.failure);
        assertEquals(Collections.singletonList("Bearer from-credentials"), bound);
        assertEquals("token", header(applier.applied, "Approov-Token"));
    }

    @Test
    public void anAuthorizationFromTheAppCredentialsIsSigned() throws Exception {
        startProtected();
        ApproovService.setServiceMutator(new ApproovDefaultMessageSigning()
                .setDefaultFactory(ApproovDefaultMessageSigning.generateDefaultSignatureParametersFactory()));
        RecordingApplier applier = attempt(new AppCredentials("authorization", "Bearer from-credentials", null, false),
                new Metadata());
        assertNull(String.valueOf(applier.failure), applier.failure);
        String input = header(applier.applied, "Signature-Input");
        assertNotNull("the call is signed", input);
        assertTrue("the authorization header is covered: " + input, input.contains("\"authorization\""));
    }

    @Test
    public void aSecureStringFromTheAppCredentialsIsSubstituted() throws Exception {
        startProtected(SECURE_KEY, "secret-from-credentials");
        ApproovService.addSubstitutionHeader("x-api-key", null);
        RecordingApplier applier = attempt(new AppCredentials("x-api-key", SECURE_KEY, null, false), new Metadata());
        assertNull(String.valueOf(applier.failure), applier.failure);
        assertEquals("secret-from-credentials", header(applier.applied, "x-api-key"));
    }

    @Test
    public void aFailureOfTheAppCredentialsFailsTheCallBeforeAnyFetch() throws Exception {
        startProtected();
        Status denied = Status.UNAUTHENTICATED.withDescription("app credentials failed");
        RecordingApplier applier = attempt(new AppCredentials("authorization", "unused", denied, false),
                new Metadata());
        assertEquals(1, applier.calls);
        assertEquals(denied, applier.failure);
        assertEquals(sdk.snapshot().toString(), 0, sdk.count("fetchApproovTokenAndWait:https://" + HOST));
    }

    @Test
    public void appCredentialsThatApplyLaterAreWaitedFor() throws Exception {
        startProtected();
        RecordingApplier applier = attempt(new AppCredentials("authorization", "from-credentials", null, true),
                start("x-app", "from-start"));
        assertNull(String.valueOf(applier.failure), applier.failure);
        assertEquals(1, applier.calls);
        assertEquals("from-start", header(applier.applied, "x-app"));
        assertEquals("from-credentials", header(applier.applied, "authorization"));
        assertNotNull("the call is protected", header(applier.applied, "Approov-Token"));
    }

    @Test
    public void control_withoutAppCredentialsTheStartMetadataIsProtected() throws Exception {
        startProtected();
        RecordingApplier applier = attempt(null, start("authorization", "from-start"));
        assertNull(String.valueOf(applier.failure), applier.failure);
        assertEquals(Collections.singletonList("from-start"), all(applier.applied, "authorization"));
        assertNotNull("the call is protected", header(applier.applied, "Approov-Token"));
    }
}
