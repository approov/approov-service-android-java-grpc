package io.approov.service.grpc;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.InputStream;

import io.grpc.Attributes;
import io.grpc.CallCredentials;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.SecurityLevel;
import io.grpc.Status;

/**
 * Checks that a call the interceptor fails is failed by its call credentials with UNAVAILABLE and the
 * Approov exception as its cause, so gRPC never creates its stream and no metadata leaves the device.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class InterceptorFailureTest {

    // a marshaller for the test method, which never carries a message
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

    // a call that records what the interceptor does with it
    private static final class RecordingCall extends ClientCall<String, String> {
        boolean started;
        boolean cancelled;
        boolean messageSent;

        @Override
        public void start(Listener<String> responseListener, Metadata headers) {
            started = true;
        }

        @Override
        public void request(int numMessages) {
        }

        @Override
        public void cancel(String message, Throwable cause) {
            cancelled = true;
        }

        @Override
        public void halfClose() {
        }

        @Override
        public void sendMessage(String message) {
            messageSent = true;
        }
    }

    // a channel that gives the recording call and keeps the call options it was given
    private static final class RecordingChannel extends Channel {
        final RecordingCall call = new RecordingCall();
        CallOptions callOptions;

        @Override
        @SuppressWarnings("unchecked")
        public <ReqT, RespT> ClientCall<ReqT, RespT> newCall(MethodDescriptor<ReqT, RespT> method,
                CallOptions callOptions) {
            this.callOptions = callOptions;
            return (ClientCall<ReqT, RespT>) call;
        }

        @Override
        public String authority() {
            return "grpc.example.com:443";
        }
    }

    // an applier that records what the call credentials did
    private static final class RecordingApplier extends CallCredentials.MetadataApplier {
        Status failure;
        int applies;
        int fails;

        @Override
        public void apply(Metadata headers) {
            applies++;
        }

        @Override
        public void fail(Status status) {
            failure = status;
            fails++;
        }
    }

    // request information for a TLS transport
    private static final CallCredentials.RequestInfo TLS_REQUEST = new CallCredentials.RequestInfo() {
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
            return "grpc.example.com:443";
        }

        @Override
        public Attributes getTransportAttrs() {
            return Attributes.EMPTY;
        }
    };

    @Before
    public void setUp() {
        ApproovService.resetForTesting();
    }

    @After
    public void tearDown() {
        ApproovService.resetForTesting();
    }

    @Test
    public void callBeforeInitializeIsFailedWithTheCause() {
        RecordingChannel channel = new RecordingChannel();
        ClientCall<String, String> call = new ApproovClientInterceptor(channel)
                .interceptCall(METHOD, CallOptions.DEFAULT, channel);
        call.start(new ClientCall.Listener<String>() {
        }, new Metadata());

        // gRPC applies the call credentials before it creates the stream
        CallCredentials credentials = channel.callOptions.getCredentials();
        assertNotNull(credentials);
        RecordingApplier applier = new RecordingApplier();
        credentials.applyRequestMetadata(TLS_REQUEST, Runnable::run, applier);

        // the stream fails with UNAVAILABLE and the Approov exception as its cause
        assertEquals(1, applier.fails);
        assertEquals(0, applier.applies);
        assertEquals(Status.Code.UNAVAILABLE, applier.failure.getCode());
        assertTrue(applier.failure.getCause() instanceof ApproovException);
        assertFalse(channel.call.messageSent);
    }
}
