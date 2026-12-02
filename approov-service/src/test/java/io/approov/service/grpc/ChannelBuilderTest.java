package io.approov.service.grpc;

import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;

import java.util.Collections;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import io.grpc.ManagedChannel;
import io.grpc.TlsChannelCredentials;

import org.junit.Test;

/**
 * ApproovChannelBuilder passes the channel settings that keep TLS to the underlying OkHttpChannelBuilder, and
 * refuses the ones that would take away the TLS setup that checks the Approov pins. Runs without the mini-SDK.
 */
public class ChannelBuilderTest {
    private static final String TARGET = "api.example.com:443";

    @Test
    @SuppressWarnings("deprecation")
    public void channelCredentialsAreRefused() {
        assertThrows(UnsupportedOperationException.class,
                () -> new ApproovChannelBuilder(TARGET, TlsChannelCredentials.create()));
        assertThrows(UnsupportedOperationException.class,
                () -> ApproovChannelBuilder.forTarget(TARGET, TlsChannelCredentials.create()));
    }

    @Test
    public void plaintextIsRefused() {
        assertThrows(UnsupportedOperationException.class, () -> ApproovChannelBuilder.forTarget(TARGET).usePlaintext());
    }

    @Test
    public void theChannelSettingsArePassedOnAndTheChannelBuilds() {
        ApproovChannelBuilder builder = ApproovChannelBuilder.forTarget(TARGET);
        assertSame(builder, builder.useTransportSecurity());
        assertSame(builder, builder.offloadExecutor(Executors.newSingleThreadExecutor()));
        assertSame(builder, builder.defaultLoadBalancingPolicy("pick_first"));
        assertSame(builder, builder.maxInboundMessageSize(8 * 1024 * 1024));
        assertSame(builder, builder.maxInboundMetadataSize(16 * 1024));
        assertSame(builder, builder.keepAliveTime(30, TimeUnit.SECONDS));
        assertSame(builder, builder.keepAliveTimeout(10, TimeUnit.SECONDS));
        assertSame(builder, builder.keepAliveWithoutCalls(true));
        assertSame(builder, builder.enableRetry());
        assertSame(builder, builder.maxRetryAttempts(3));
        assertSame(builder, builder.maxHedgedAttempts(3));
        assertSame(builder, builder.retryBufferSize(1024 * 1024));
        assertSame(builder, builder.perRpcBufferLimit(1024 * 1024));
        assertSame(builder, builder.maxTraceEvents(10));
        assertSame(builder, builder.defaultServiceConfig(Collections.<String, Object>emptyMap()));
        assertSame(builder, builder.disableServiceConfigLookUp());
        assertSame(builder, builder.disableRetry());
        ManagedChannel channel = builder.build();
        channel.shutdownNow();
    }
}
