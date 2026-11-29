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

import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status;

/**
 * Checks that a call the interceptor fails is closed for the app with the Approov exception as its
 * cause, and that the call is never started on the channel, so no metadata leaves the device.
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

    // a channel that gives the recording call
    private static final class RecordingChannel extends Channel {
        final RecordingCall call = new RecordingCall();

        @Override
        @SuppressWarnings("unchecked")
        public <ReqT, RespT> ClientCall<ReqT, RespT> newCall(MethodDescriptor<ReqT, RespT> method,
                CallOptions callOptions) {
            return (ClientCall<ReqT, RespT>) call;
        }

        @Override
        public String authority() {
            return "grpc.example.com:443";
        }
    }

    // a listener that records the close
    private static final class RecordingListener extends ClientCall.Listener<String> {
        Status status;
        int closes;

        @Override
        public void onClose(Status status, Metadata trailers) {
            this.status = status;
            closes++;
        }
    }

    @Before
    public void setUp() {
        ApproovService.resetForTesting();
    }

    @After
    public void tearDown() {
        ApproovService.resetForTesting();
    }

    @Test
    public void callBeforeInitializeIsClosedWithTheCause() {
        RecordingChannel channel = new RecordingChannel();
        ClientCall<String, String> call = new ApproovClientInterceptor(channel)
                .interceptCall(METHOD, CallOptions.DEFAULT, channel);
        RecordingListener listener = new RecordingListener();

        call.start(listener, new Metadata());
        call.request(1);
        call.sendMessage("request");
        call.halfClose();

        // the app gets one close with the Approov exception as its cause
        assertEquals(1, listener.closes);
        assertNotNull(listener.status);
        assertEquals(Status.Code.UNAVAILABLE, listener.status.getCode());
        assertTrue(listener.status.getCause() instanceof ApproovException);

        // the call never reaches the channel
        assertFalse(channel.call.started);
        assertFalse(channel.call.messageSent);
    }
}
