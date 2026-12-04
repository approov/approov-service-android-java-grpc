package io.approov.service.grpc;

import static io.approov.service.grpc.PinningTestSupport.WRONG_PIN;
import static io.approov.service.grpc.PinningTestSupport.list;
import static io.approov.service.grpc.PinningTestSupport.loggedByAny;
import static io.approov.service.grpc.PinningTestSupport.presenting;
import static io.approov.service.grpc.PinningTestSupport.verifier;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.util.Log;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLog;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import javax.net.ssl.HostnameVerifier;
import javax.net.ssl.SSLSession;

import io.grpc.okhttp.OkHttpChannelBuilder;
import okhttp3.tls.HeldCertificate;

/**
 * The pinning hook, handlePinningShouldProcessRequest, is never asked: the pins of an Approov API domain are
 * always checked, whatever the installed mutator answers, and a hook that throws has no effect. Each channel
 * built by ApproovChannelBuilder checks its connections with the pinning verifier.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class PinningHookTest {
    private static final HeldCertificate SERVER = new HeldCertificate.Builder().commonName("localhost").build();

    private PinningTestSupport.FakePinSource source;
    private SSLSession session;

    // the hosts the pinning hook was asked about, in order
    private final List<String> asked = Collections.synchronizedList(new ArrayList<String>());

    @Before
    public void setUp() {
        ShadowLog.reset();
        ApproovService.resetForTesting();
        ApproovPinningHostnameVerifier.resetWarnings();
        source = new PinningTestSupport.FakePinSource().set("localhost", list(WRONG_PIN));
        session = presenting(SERVER);
    }

    @After
    public void tearDown() {
        ApproovService.resetForTesting();
        ApproovPinningHostnameVerifier.resetWarnings();
        ShadowLog.reset();
    }

    // a mutator whose pinning hook records the host it is asked about and answers with the decision given
    private ApproovServiceMutator pinningDecidedBy(boolean pin) {
        return new ApproovServiceMutator() {
            @Override
            public boolean handlePinningShouldProcessRequest(String hostname) {
                asked.add(hostname);
                return pin;
            }
        };
    }

    @Test
    public void aHostIsPinnedByDefault() {
        assertFalse(verifier(source).verify("localhost", session));
    }

    @Test
    public void theHookIsNeverAsked() {
        ApproovService.setServiceMutator(pinningDecidedBy(true));
        ApproovPinningHostnameVerifier verifier = verifier(source);
        assertFalse(verifier.verify("LocalHost.", session));
        assertFalse(verifier.verify("localhost", session));
        assertEquals(0, asked.size());
    }

    @Test
    public void aHookThatOptsOutDoesNotSkipThePins() {
        ApproovService.setServiceMutator(pinningDecidedBy(false));
        assertFalse(verifier(source).verify("localhost", session));
        assertEquals(0, asked.size());
        assertEquals(1, source.reads);
    }

    @Test
    public void aHookThatThrowsHasNoEffect() {
        ApproovService.setServiceMutator(new ApproovServiceMutator() {
            @Override
            public boolean handlePinningShouldProcessRequest(String hostname) {
                throw new IllegalStateException("hook failed");
            }
        });
        source.set("localhost", list());
        assertTrue(verifier(source).verify("localhost", session));
        assertEquals(1, source.reads);
        assertTrue(loggedByAny(Log.ERROR).isEmpty());
    }

    @Test
    public void aChannelBuilderChecksItsConnectionsWithThePinningVerifier() throws Exception {
        ApproovChannelBuilder builder = ApproovChannelBuilder.forAddress("localhost", 443);
        Field field = OkHttpChannelBuilder.class.getDeclaredField("hostnameVerifier");
        field.setAccessible(true);
        HostnameVerifier installed = (HostnameVerifier) field.get(builder.channelBuilder);
        assertTrue(String.valueOf(installed), installed instanceof ApproovPinningHostnameVerifier);
    }
}
