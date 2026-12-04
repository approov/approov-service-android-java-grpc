package io.approov.service.grpc;

import static io.approov.service.grpc.PinningTestSupport.WRONG_PIN;
import static io.approov.service.grpc.PinningTestSupport.list;
import static io.approov.service.grpc.PinningTestSupport.logged;
import static io.approov.service.grpc.PinningTestSupport.pin;
import static io.approov.service.grpc.PinningTestSupport.presenting;
import static io.approov.service.grpc.PinningTestSupport.unverified;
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

import java.util.Collections;
import java.util.List;

import javax.net.ssl.SSLSession;

import okhttp3.tls.HeldCertificate;

/**
 * Pin lookup and the pin decisions of the pinning HostnameVerifier. The pins of a connection are looked up exactly
 * per host, without regard to case and ignoring one trailing dot, on both the host and the keys of the SDK pin set.
 * The "*" key is the managed trust roots of a listed host with no pins of its own, never a pattern. A listed host
 * with no pins and no managed trust roots connects on OS trust with one warning per host. A pin set that cannot be
 * read fails the handshake closed with one error log. A pin mismatch fails the handshake, logged at error level
 * without any pin. Before initialization and in bypass mode only the delegate decides. A failure in the check never
 * reaches the app as an exception.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class PinLookupTest {
    private static final String OS_TRUST_WARNING =
            "Approov domain localhost: no pins and no managed trust roots, OS trust only";

    private static final HeldCertificate SERVER = new HeldCertificate.Builder().commonName("localhost").build();

    private PinningTestSupport.FakePinSource source;
    private String rightPin;
    private SSLSession session;

    @Before
    public void setUp() throws Exception {
        ShadowLog.reset();
        ApproovService.resetForTesting();
        ApproovPinningHostnameVerifier.resetWarnings();
        source = new PinningTestSupport.FakePinSource();
        rightPin = pin(SERVER);
        session = presenting(SERVER);
    }

    @After
    public void tearDown() {
        ApproovService.resetForTesting();
        ApproovPinningHostnameVerifier.resetWarnings();
        ShadowLog.reset();
    }

    private boolean verify(String host) {
        return verifier(source).verify(host, session);
    }

    @Test
    public void aMatchingPinIsAccepted() {
        source.set("localhost", list(WRONG_PIN, rightPin));
        assertTrue(verify("localhost"));
        assertEquals(Collections.emptyList(), logged(Log.ERROR));
    }

    @Test
    public void aMismatchIsRejectedWithOneErrorNamingTheHostAndNoPin() {
        source.set("localhost", list(WRONG_PIN));
        assertFalse(verify("localhost"));
        List<String> errors = logged(Log.ERROR);
        assertEquals(Collections.singletonList("Approov pinning: no pin matches for localhost"), errors);
        for (ShadowLog.LogItem item : ShadowLog.getLogs())
            assertFalse("never a pin: " + item.msg, (item.msg != null) && item.msg.contains(WRONG_PIN));
    }

    @Test
    public void aKeyMatchesWithoutRegardToCase() {
        source.set("LocalHost", list(WRONG_PIN));
        assertFalse("a key LocalHost pins localhost", verify("localhost"));
        source.set("LOCALHOST", list(rightPin));
        assertTrue(verify("localhost"));
        source.set("localhost", list(WRONG_PIN));
        assertFalse("a key localhost pins LocalHost", verify("LocalHost"));
    }

    @Test
    public void oneTrailingDotIsIgnoredOnTheKeyAndTheHost() {
        source.set("localhost.", list(WRONG_PIN));
        assertFalse("a key localhost. pins localhost", verify("localhost"));
        source.set("localhost", list(WRONG_PIN));
        assertFalse("localhost. is checked against the pins of localhost", verify("localhost."));
        source.set("localhost.", list(rightPin));
        assertTrue(verify("LOCALHOST."));
    }

    @Test
    public void thePinsOfEverySpellingOfTheHostApply() {
        source.set("localhost", list(WRONG_PIN), "LocalHost", list(rightPin));
        assertTrue(verify("localhost"));
    }

    @Test
    public void theHostIsNormalizedForTheLookup() {
        assertEquals("api.example.com", ApproovService.normalizeHost("API.Example.COM."));
        assertEquals("api.example.com.", ApproovService.normalizeHost("api.example.com.."));
    }

    @Test
    public void theManagedTrustRootsApplyToAListedHostWithNoPins() {
        source.set("LocalHost", list(), "*", list(WRONG_PIN));
        assertFalse(verify("localhost"));
        source.set("localhost", list(), "*", list(rightPin));
        assertTrue(verify("localhost"));
        source.set("localhost", null, "*", list(WRONG_PIN));
        assertFalse("a domain with no pin list gets the managed trust roots", verify("localhost"));
        assertEquals(Collections.emptyList(), logged(Log.WARN));
    }

    @Test
    public void theManagedTrustRootsNeverApplyToAHostThatIsNotListed() {
        source.set("api.example.com", list(WRONG_PIN), "*", list(WRONG_PIN));
        assertTrue(verify("localhost"));
        assertEquals(Collections.emptyList(), logged(Log.WARN));
        assertEquals(Collections.emptyList(), logged(Log.ERROR));
    }

    @Test
    public void aDomainNeverPinsAnotherHost() {
        source.set("localhost", list(WRONG_PIN));
        assertTrue("a domain does not pin its subdomain", verify("api.localhost"));
        source.set("api.localhost", list(WRONG_PIN));
        assertTrue("a subdomain does not pin its parent", verify("localhost"));
        source.set("*.localhost", list(WRONG_PIN));
        assertTrue("a pattern key is not a pattern", verify("api.localhost"));
    }

    @Test
    public void aListedHostWithNoPinsAndNoManagedTrustRootsIsWarnedOncePerHost() {
        source.set("localhost", list());
        assertTrue(verify("localhost"));
        assertTrue(verify("LocalHost."));
        source.set("localhost", list(), "*", list());
        assertTrue("an empty managed trust root set is the same as an absent one", verify("localhost"));
        assertEquals(Collections.singletonList(OS_TRUST_WARNING), logged(Log.WARN));

        source.set("other.localhost", list());
        assertTrue(verify("other.localhost"));
        assertEquals("each host is warned of once", 2, logged(Log.WARN).size());
    }

    @Test
    public void noWarningWhenAnotherSpellingOfTheHostHasPins() {
        source.set("localhost", list(), "LOCALHOST", list(WRONG_PIN));
        assertFalse(verify("localhost"));
        assertEquals(Collections.emptyList(), logged(Log.WARN));
    }

    @Test
    public void pinsThatCannotBeReadFailClosedWithOneError() {
        source.failure = new IllegalStateException("pins not ready");
        assertFalse(verify("localhost"));
        List<String> errors = logged(Log.ERROR);
        assertEquals(errors.toString(), 1, errors.size());
        assertTrue(errors.get(0), errors.get(0).startsWith("Approov pinning: pins unavailable for localhost: "));
        assertTrue(errors.get(0), errors.get(0).contains("pins not ready"));

        // a host that is not listed is also failed, as the pins of no host are known
        assertFalse(verify("not-listed.example.com"));
        assertEquals(2, logged(Log.ERROR).size());
    }

    @Test
    public void aMissingPinSetFailsClosed() {
        source.pins = null;
        assertFalse(verify("localhost"));
        List<String> errors = logged(Log.ERROR);
        assertEquals(errors.toString(), 1, errors.size());
        assertTrue(errors.get(0), errors.get(0).contains("getPins returned no pins"));
    }

    @Test
    public void withoutProtectionOnlyTheDelegateDecidesAndThePinsAreNotRead() {
        source.protectionEnabled = false;
        source.set("localhost", list(WRONG_PIN));
        assertTrue(verify("localhost"));
        assertFalse(new ApproovPinningHostnameVerifier((hostname, sslSession) -> false,
                PinningTestSupport.asPresented(), source).verify("localhost", session));
        assertEquals(0, source.reads);
    }

    @Test
    public void aDelegateRejectionIsFinal() {
        source.set("localhost", list(rightPin));
        assertFalse(new ApproovPinningHostnameVerifier((hostname, sslSession) -> false,
                PinningTestSupport.asPresented(), source).verify("localhost", session));
        assertEquals(0, source.reads);
    }

    @Test
    public void aFailingDelegateFailsClosedWithoutThrowing() {
        source.set("localhost", list(rightPin));
        ApproovPinningHostnameVerifier failing = new ApproovPinningHostnameVerifier((hostname, sslSession) -> {
            throw new IllegalStateException("delegate failed");
        }, PinningTestSupport.asPresented(), source);
        assertFalse(failing.verify("localhost", session));
        List<String> errors = logged(Log.ERROR);
        assertEquals(errors.toString(), 1, errors.size());
        assertTrue(errors.get(0), errors.get(0).contains("delegate failed"));
    }

    @Test
    public void peerCertificatesThatCannotBeReadMatchNoPin() {
        source.set("localhost", list(rightPin));
        assertFalse(verifier(source).verify("localhost", unverified()));
        assertEquals(Collections.singletonList("Approov pinning: no pin matches for localhost"),
                logged(Log.ERROR));
    }

    @Test
    public void unreadablePeerCertificatesOfAHostWithNoPinsAreNotChecked() {
        source.set("localhost", list());
        assertTrue(verifier(source).verify("localhost", unverified()));
    }
}
