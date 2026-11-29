//
// MIT License
//
// Copyright (c) 2016-present, Critical Blue Ltd.
//
// Permission is hereby granted, free of charge, to any person obtaining a copy of this software and associated
// documentation files (the "Software"), to deal in the Software without restriction, including without limitation the
// rights to use, copy, modify, merge, publish, distribute, sublicense, and/or sell copies of the Software, and to
// permit persons to whom the Software is furnished to do so, subject to the following conditions:
//
// The above copyright notice and this permission notice shall be included in all copies or substantial portions of the
// Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE
// WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR
// COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR
// OTHERWISE, ARISING FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.

package io.approov.service.grpc;

import java.net.URI;
import java.net.URISyntaxException;

import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ForwardingClientCall.SimpleForwardingClientCall;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status;

public class ApproovClientInterceptor implements ClientInterceptor {

    /** Host for which to fetch Approov tokens */
    private final String host;

    /** Port of the channel, or -1 if the authority names none */
    private final int port;

    /**
     * Constructs a new interceptor that adds Approov tokens.
     *
     * @param authority is the channel authority, such as "host:port"
     */
    private ApproovClientInterceptor(URI authority) {
        this.host = authority.getHost();
        this.port = authority.getPort();
    }

    /**
     * Constructs a new interceptor that adds Approov tokens.
     *
     * @param channel is the channel for which to fetch the Approov token
     */
    public ApproovClientInterceptor(Channel channel) {
        this(parseAuthority(channel.authority()));
    }

    /**
     * Parses a channel authority, as a URI with this authority gives its host and port.
     *
     * @param authority is the channel authority, such as "host:port"
     * @return the URI with the authority
     * @throws IllegalArgumentException if the authority is not valid
     */
    static URI parseAuthority(String authority) {
        try {
            return new URI(null, authority, null, null, null);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid authority: " + authority, e);
        }
    }

    @Override
    public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(
            MethodDescriptor<ReqT, RespT> method,
            CallOptions callOptions, Channel next) {
        // capture the RPC path ("/package.Service/Method") so it can be threaded through to message
        // signing (@path / @target-uri derived components) and exclusion URL matching
        String path = "/" + method.getFullMethodName();
        return new ApproovClientCall<>(next.newCall(method, callOptions), path);
    }

    /**
     * Call to a remote method where an Approov token is added to the metadata (i.e. headers) for channels to hosts that
     * are configured to be Approov protected.
     * Note that an invocation of start may cause an Approov token to be fetched over the network. If the Approov
     * processing fails, the call is not started on the channel, so no metadata is sent. The app gets the call closed
     * with status UNAVAILABLE and the ApproovException as its cause, and any later use of the call does nothing.
     */
    private final class ApproovClientCall<ReqT, RespT> extends SimpleForwardingClientCall<ReqT, RespT> {

        /** RPC path ("/package.Service/Method") threaded through for signing and exclusion matching */
        private final String path;

        /** true if the Approov processing failed, so the call is closed and never started on the channel */
        private volatile boolean failed;

        // Non private to avoid synthetic class
        ApproovClientCall(ClientCall<ReqT, RespT> call, String path) {
            super(call);
            this.path = path;
        }

        @Override
        public void start(Listener<RespT> responseListener, Metadata headers) {
            try {
                ApproovService.addApproov(host, port, path, headers);
            } catch (Exception e) {
                // the call is closed for the app with the cause, and never reaches the channel
                failed = true;
                responseListener.onClose(Status.UNAVAILABLE.withDescription(e.getMessage()).withCause(e), new Metadata());
                return;
            }
            super.start(responseListener, headers);
        }

        @Override
        public void request(int numMessages) {
            if (!failed)
                super.request(numMessages);
        }

        @Override
        public void cancel(String message, Throwable cause) {
            if (!failed)
                super.cancel(message, cause);
        }

        @Override
        public void halfClose() {
            if (!failed)
                super.halfClose();
        }

        @Override
        public void sendMessage(ReqT message) {
            if (!failed)
                super.sendMessage(message);
        }

        @Override
        public boolean isReady() {
            return !failed && super.isReady();
        }

        @Override
        public void setMessageCompression(boolean enabled) {
            if (!failed)
                super.setMessageCompression(enabled);
        }
    }

}

