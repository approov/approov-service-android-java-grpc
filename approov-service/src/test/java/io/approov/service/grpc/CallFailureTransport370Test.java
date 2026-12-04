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

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.grpc.ClientCall;
import io.grpc.CallOptions;
import io.grpc.InsecureServerCredentials;
import io.grpc.ManagedChannel;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import io.grpc.okhttp.OkHttpChannelBuilder;
import io.grpc.okhttp.OkHttpServerBuilder;

/**
 * When the Approov call credentials fail a call after initialize, the real gRPC transport closes the call with
 * UNAVAILABLE and the Approov exception as its cause, and the call never reaches the server. The call is a call
 * without TLS to an Approov API domain under CLOSE_FAILURE: the channel's authority is the API domain, so the
 * interceptor processes it, and the mini SDK answers BAD_URL for its http URL.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class CallFailureTransport370Test extends RequestPathTestBase {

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

    private final List<Metadata> received = Collections.synchronizedList(new ArrayList<Metadata>());
    private Server server;
    private ManagedChannel channel;

    @After
    public void tearDown() throws Exception {
        if (channel != null)
            channel.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
        if (server != null)
            server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS);
    }

    private void startServer() throws Exception {
        ServerServiceDefinition service = ServerServiceDefinition.builder("pkg.Service")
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
        server = OkHttpServerBuilder.forPort(0, InsecureServerCredentials.create()).addService(service).build().start();
        // plaintext to the local server, with the API domain as the authority the interceptor sees
        channel = OkHttpChannelBuilder.forAddress("localhost", server.getPort()).usePlaintext()
                .overrideAuthority(HOST + ":443").build();
    }

    private Status call() throws Exception {
        ClientCall<String, String> call = new ApproovClientInterceptor(channel)
                .interceptCall(METHOD, CallOptions.DEFAULT, channel);
        CountDownLatch closed = new CountDownLatch(1);
        Status[] status = new Status[1];
        call.start(new ClientCall.Listener<String>() {
            @Override
            public void onClose(Status s, Metadata trailers) {
                status[0] = s;
                closed.countDown();
            }
        }, new Metadata());
        call.request(1);
        call.sendMessage("request");
        call.halfClose();
        assertTrue("the call did not close", closed.await(10, TimeUnit.SECONDS));
        return status[0];
    }

    @Test
    public void aFailedCallIsClosedUnavailableAndNeverReachesTheServer() throws Exception {
        startProtected();
        startServer();
        Status status = call();
        assertEquals(String.valueOf(status), Status.Code.UNAVAILABLE, status.getCode());
        assertTrue(String.valueOf(status.getCause()), status.getCause() instanceof ApproovException);
        assertEquals("the server received the call", 0, received.size());
    }

    @Test
    public void control_alwaysProceedDeliversTheSameCall() throws Exception {
        startProtected();
        ApproovService.setServiceMutator(ApproovServiceMutator.ALWAYS_PROCEED);
        startServer();
        Status status = call();
        assertEquals(String.valueOf(status), Status.Code.OK, status.getCode());
        assertEquals(1, received.size());
    }
}
