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

import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.HttpsURLConnection;

import io.grpc.BinaryLog;
import io.grpc.ChannelCredentials;
import io.grpc.ClientTransportFilter;
import io.grpc.ClientInterceptor;
import io.grpc.CompressorRegistry;
import io.grpc.DecompressorRegistry;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.NameResolver;
import io.grpc.ProxyDetector;
import io.grpc.okhttp.OkHttpChannelBuilder;

public class ApproovChannelBuilder extends ManagedChannelBuilder<ApproovChannelBuilder> {

    OkHttpChannelBuilder channelBuilder;

    public ApproovChannelBuilder(String target) {
        channelBuilder = OkHttpChannelBuilder.forTarget(target);
        channelBuilder.hostnameVerifier(pinningHostnameVerifier());
    }

    /**
     * Not supported. Channel credentials replace the TLS setup that checks the Approov pins, so this always
     * throws UnsupportedOperationException. Use ApproovChannelBuilder(String) and add any call credentials
     * to the calls.
     *
     * @param target is the gRPC target
     * @param creds are the channel credentials
     * @throws UnsupportedOperationException always
     * @deprecated channel credentials are not supported, and this will be removed in a future major version
     */
    @Deprecated
    public ApproovChannelBuilder(String target, ChannelCredentials creds) {
        throw new UnsupportedOperationException(CHANNEL_CREDENTIALS_NOT_SUPPORTED);
    }

    // the message of the exception for channel credentials, which would replace the pinning TLS setup
    private static final String CHANNEL_CREDENTIALS_NOT_SUPPORTED =
            "ChannelCredentials are not supported: they replace the TLS setup that checks the Approov pins";

    /**
     * Makes the HostnameVerifier that checks the Approov pins of the host at each TLS handshake, after the
     * platform default HostnameVerifier passes.
     *
     * @return the pinning HostnameVerifier
     */
    private static HostnameVerifier pinningHostnameVerifier() {
        return new ApproovPinningHostnameVerifier(HttpsURLConnection.getDefaultHostnameVerifier());
    }

    public static ApproovChannelBuilder forAddress(String host, int port) {
        // an IPv6 literal is placed in brackets, so that the port can be told apart
        String authorityHost = (host.indexOf(':') >= 0) && !host.startsWith("[") ? "[" + host + "]" : host;
        return new ApproovChannelBuilder(authorityHost + ":" + port);
    }

    public static ApproovChannelBuilder forTarget(String target) {
        return new ApproovChannelBuilder(target);
    }

    /**
     * Not supported, as ApproovChannelBuilder(String, ChannelCredentials) is not.
     *
     * @param target is the gRPC target
     * @param creds are the channel credentials
     * @return never
     * @throws UnsupportedOperationException always
     * @deprecated channel credentials are not supported, and this will be removed in a future major version
     */
    @Deprecated
    public static ApproovChannelBuilder forTarget(String target, ChannelCredentials creds) {
        throw new UnsupportedOperationException(CHANNEL_CREDENTIALS_NOT_SUPPORTED);
    }

    @Override
    public ApproovChannelBuilder directExecutor() {
        channelBuilder.directExecutor();
        return this;
    }

    @Override
    public ApproovChannelBuilder executor(Executor executor) {
        channelBuilder.executor(executor);
        return this;
    }

    @Override
    public ApproovChannelBuilder intercept(ClientInterceptor... interceptors) {
        channelBuilder.intercept(interceptors);
        return this;
    }

    @Override
    public ApproovChannelBuilder intercept(List<io.grpc.ClientInterceptor> list) {
        channelBuilder.intercept(list);
        return this;
    }

    @Override
    public ApproovChannelBuilder userAgent(String userAgent) {
        channelBuilder.userAgent(userAgent);
        return this;
    }

    @Override
    public ApproovChannelBuilder overrideAuthority(String authority) {
        channelBuilder.overrideAuthority(authority);
        return this;
    }

    @Override
    @Deprecated
    public ApproovChannelBuilder nameResolverFactory(NameResolver.Factory resolverFactory) {
        channelBuilder.nameResolverFactory(resolverFactory);
        return this;
    }

    @Override
    public ApproovChannelBuilder decompressorRegistry(DecompressorRegistry registry) {
        channelBuilder.decompressorRegistry(registry);
        return this;
    }

    @Override
    public ApproovChannelBuilder compressorRegistry(CompressorRegistry registry) {
        channelBuilder.compressorRegistry(registry);
        return this;
    }

    @Override
    public ApproovChannelBuilder idleTimeout(long value, TimeUnit unit) {
        channelBuilder.idleTimeout(value, unit);
        return this;
    }

    @Override
    public ApproovChannelBuilder offloadExecutor(Executor executor) {
        channelBuilder.offloadExecutor(executor);
        return this;
    }

    @Override
    public ApproovChannelBuilder addTransportFilter(ClientTransportFilter filter) {
        channelBuilder.addTransportFilter(filter);
        return this;
    }

    /**
     * Not supported. A plaintext channel has no TLS, so it gets no Approov protection and no pin check.
     *
     * @return never
     * @throws UnsupportedOperationException always
     */
    @Override
    public ApproovChannelBuilder usePlaintext() {
        throw new UnsupportedOperationException(
                "usePlaintext is not supported: a channel without TLS gets no Approov protection");
    }

    @Override
    public ApproovChannelBuilder useTransportSecurity() {
        channelBuilder.useTransportSecurity();
        return this;
    }

    @Override
    public ApproovChannelBuilder defaultLoadBalancingPolicy(String policy) {
        channelBuilder.defaultLoadBalancingPolicy(policy);
        return this;
    }

    @Override
    public ApproovChannelBuilder maxInboundMessageSize(int bytes) {
        channelBuilder.maxInboundMessageSize(bytes);
        return this;
    }

    @Override
    public ApproovChannelBuilder maxInboundMetadataSize(int bytes) {
        channelBuilder.maxInboundMetadataSize(bytes);
        return this;
    }

    @Override
    public ApproovChannelBuilder keepAliveTime(long keepAliveTime, TimeUnit timeUnit) {
        channelBuilder.keepAliveTime(keepAliveTime, timeUnit);
        return this;
    }

    @Override
    public ApproovChannelBuilder keepAliveTimeout(long keepAliveTimeout, TimeUnit timeUnit) {
        channelBuilder.keepAliveTimeout(keepAliveTimeout, timeUnit);
        return this;
    }

    @Override
    public ApproovChannelBuilder keepAliveWithoutCalls(boolean enable) {
        channelBuilder.keepAliveWithoutCalls(enable);
        return this;
    }

    @Override
    public ApproovChannelBuilder maxRetryAttempts(int maxRetryAttempts) {
        channelBuilder.maxRetryAttempts(maxRetryAttempts);
        return this;
    }

    @Override
    public ApproovChannelBuilder maxHedgedAttempts(int maxHedgedAttempts) {
        channelBuilder.maxHedgedAttempts(maxHedgedAttempts);
        return this;
    }

    @Override
    public ApproovChannelBuilder retryBufferSize(long bytes) {
        channelBuilder.retryBufferSize(bytes);
        return this;
    }

    @Override
    public ApproovChannelBuilder perRpcBufferLimit(long bytes) {
        channelBuilder.perRpcBufferLimit(bytes);
        return this;
    }

    @Override
    public ApproovChannelBuilder disableRetry() {
        channelBuilder.disableRetry();
        return this;
    }

    @Override
    public ApproovChannelBuilder enableRetry() {
        channelBuilder.enableRetry();
        return this;
    }

    @Override
    public ApproovChannelBuilder setBinaryLog(BinaryLog binaryLog) {
        channelBuilder.setBinaryLog(binaryLog);
        return this;
    }

    @Override
    public ApproovChannelBuilder maxTraceEvents(int maxTraceEvents) {
        channelBuilder.maxTraceEvents(maxTraceEvents);
        return this;
    }

    @Override
    public ApproovChannelBuilder proxyDetector(ProxyDetector proxyDetector) {
        channelBuilder.proxyDetector(proxyDetector);
        return this;
    }

    @Override
    public ApproovChannelBuilder defaultServiceConfig(Map<String, ?> serviceConfig) {
        channelBuilder.defaultServiceConfig(serviceConfig);
        return this;
    }

    @Override
    public ApproovChannelBuilder disableServiceConfigLookUp() {
        channelBuilder.disableServiceConfigLookUp();
        return this;
    }

    @Override
    public ManagedChannel build() {
        return channelBuilder.build();
    }

}
