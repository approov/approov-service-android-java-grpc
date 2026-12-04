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
import java.util.ArrayList;
import java.util.concurrent.Executor;

import io.grpc.Attributes;
import io.grpc.CallCredentials;
import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.ClientInterceptor;
import io.grpc.ForwardingClientCall.SimpleForwardingClientCall;
import io.grpc.Grpc;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.SecurityLevel;
import io.grpc.Status;

/**
 * Adds Approov protection to each call on a channel. The protection is added when gRPC creates the stream
 * of the call on a transport, as only then is it known whether the call uses TLS. A call that does not use
 * TLS gets no Approov protection, and a call to an Approov API domain without TLS fails unless the service
 * mutator lets it proceed. The interceptor attaches call credentials to each call, in place of any call
 * credentials the app set. They apply the app's call credentials first, so the Approov processing sees the
 * app's metadata and then the metadata of the app's call credentials, in the order gRPC sends them. The
 * interceptor must run after any interceptor that sets call credentials or reads the app's metadata.
 */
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

    /**
     * Determines if the transport of a call uses TLS. Only a transport with the PRIVACY_AND_INTEGRITY
     * security level and an SSL session does.
     *
     * @param requestInfo is the information gRPC gives the call credentials of the call
     * @return true if the call uses TLS, false otherwise
     */
    static boolean isTls(CallCredentials.RequestInfo requestInfo) {
        if (requestInfo.getSecurityLevel() != SecurityLevel.PRIVACY_AND_INTEGRITY)
            return false;
        Attributes transportAttrs = requestInfo.getTransportAttrs();
        return (transportAttrs != null) && (transportAttrs.get(Grpc.TRANSPORT_ATTR_SSL_SESSION) != null);
    }

    /**
     * Moves the app's metadata out of the metadata of a call, except the keys reserved by gRPC, which
     * start with "grpc-". The call credentials put it back with the Approov changes, as they can only add
     * to the metadata of the call.
     *
     * @param headers is the metadata of the call, from which the app's metadata is removed
     * @return the app's metadata
     */
    static Metadata takeAppMetadata(Metadata headers) {
        Metadata taken = new Metadata();
        for (String name : new ArrayList<>(headers.keys())) {
            if (name.startsWith("grpc-"))
                continue;
            if (name.endsWith(Metadata.BINARY_HEADER_SUFFIX)) {
                Metadata.Key<byte[]> key = Metadata.Key.of(name, Metadata.BINARY_BYTE_MARSHALLER);
                Iterable<byte[]> values = headers.removeAll(key);
                if (values != null) {
                    for (byte[] value : values)
                        taken.put(key, value);
                }
            } else {
                Metadata.Key<String> key = Metadata.Key.of(name, Metadata.ASCII_STRING_MARSHALLER);
                Iterable<String> values = headers.removeAll(key);
                if (values != null) {
                    for (String value : values)
                        taken.put(key, value);
                }
            }
        }
        return taken;
    }

    @Override
    public <ReqT, RespT> ClientCall<ReqT, RespT> interceptCall(
            MethodDescriptor<ReqT, RespT> method,
            CallOptions callOptions, Channel next) {
        // capture the RPC path ("/package.Service/Method") so it can be threaded through to message
        // signing (@path / @target-uri derived components) and exclusion URL matching
        String path = "/" + method.getFullMethodName();

        // the Approov call credentials apply the app's own call credentials first, so that the Approov
        // processing sees their metadata too
        ApproovCallCredentials credentials = new ApproovCallCredentials(path, callOptions.getCredentials());
        return new ApproovClientCall<>(next.newCall(method, callOptions.withCallCredentials(credentials)),
                credentials);
    }

    /**
     * Call credentials that add the Approov protection to the metadata of one call. gRPC applies them on
     * each attempt of the call, when it creates the stream on a transport, so each attempt starts from the
     * app's metadata and fetches its own token. They first apply the app's own call credentials, if any.
     * The Approov processing then gets the app's metadata followed by the metadata of the app's call
     * credentials, which is the order gRPC sends them in. So a binding header, a secure string placeholder
     * or a header to sign that the app's call credentials add is processed, and a repeated header keeps
     * its gRPC order. If the app's call credentials fail, the stream fails with their status before any
     * Approov processing. If the Approov processing fails, the stream fails with status UNAVAILABLE and the
     * ApproovException as its cause. In both cases nothing is sent.
     */
    private final class ApproovCallCredentials extends CallCredentials {

        /** RPC path ("/package.Service/Method") threaded through for signing and exclusion matching */
        private final String path;

        /** the app's own call credentials, or null if the app set none */
        private final CallCredentials appCredentials;

        /** the service mutator installed when the call started, which decides for each attempt */
        private final ApproovServiceMutator mutator;

        /** the app's metadata, taken from the call when it starts */
        private volatile Metadata appMetadata;

        ApproovCallCredentials(String path, CallCredentials appCredentials) {
            this.path = path;
            this.appCredentials = appCredentials;
            this.mutator = ApproovService.getServiceMutator();
        }

        @Override
        public void applyRequestMetadata(RequestInfo requestInfo, Executor appExecutor, MetadataApplier applier) {
            final boolean tls = isTls(requestInfo);
            final Metadata app = appMetadata;
            if (appCredentials == null) {
                process(app, null, tls, appExecutor, applier);
                return;
            }

            // an exception from the app's call credentials goes to gRPC, which fails the stream as it does
            // for call credentials without the interceptor
            appCredentials.applyRequestMetadata(requestInfo, appExecutor, new MetadataApplier() {
                @Override
                public void apply(Metadata credentialMetadata) {
                    process(app, credentialMetadata, tls, appExecutor, applier);
                }

                @Override
                public void fail(Status status) {
                    applier.fail(status);
                }
            });
        }

        /**
         * Adds the Approov protection to the app's metadata followed by the metadata of the app's call
         * credentials, on the app executor, as the token fetch can block, and applies the result.
         *
         * @param app is the app's metadata, or null if the call did not start
         * @param credentialMetadata is the metadata of the app's call credentials, or null if none
         * @param tls is true if the transport of the call uses TLS
         * @param appExecutor is the executor for work that can block
         * @param applier is the applier of the call credentials
         */
        private void process(Metadata app, Metadata credentialMetadata, boolean tls, Executor appExecutor,
                MetadataApplier applier) {
            try {
                appExecutor.execute(() -> {
                    Metadata headers = new Metadata();
                    if (app != null)
                        headers.merge(app);
                    if (credentialMetadata != null)
                        headers.merge(credentialMetadata);
                    try {
                        ApproovService.addApproov(host, port, path, headers, tls, mutator);
                    } catch (Exception e) {
                        applier.fail(Status.UNAVAILABLE.withDescription(e.getMessage()).withCause(e));
                        return;
                    }
                    applier.apply(headers);
                });
            } catch (RuntimeException e) {
                applier.fail(Status.UNAVAILABLE.withDescription(e.getMessage()).withCause(e));
            }
        }
    }

    /**
     * Call to a remote method that takes the app's metadata when it starts, so that its call credentials
     * can add it back with the Approov protection.
     */
    private static final class ApproovClientCall<ReqT, RespT> extends SimpleForwardingClientCall<ReqT, RespT> {

        /** the call credentials that add the Approov protection to this call */
        private final ApproovCallCredentials credentials;

        // Non private to avoid synthetic class
        ApproovClientCall(ClientCall<ReqT, RespT> call, ApproovCallCredentials credentials) {
            super(call);
            this.credentials = credentials;
        }

        @Override
        public void start(Listener<RespT> responseListener, Metadata headers) {
            credentials.appMetadata = takeAppMetadata(headers);
            super.start(responseListener, headers);
        }
    }

}
