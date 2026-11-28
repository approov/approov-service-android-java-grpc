package io.approov.service.grpc;

import static io.approov.service.grpc.PinningTestSupport.list;
import static io.approov.service.grpc.PinningTestSupport.pin;
import static io.approov.service.grpc.PinningTestSupport.presenting;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.ConscryptMode;

import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.X509ExtendedKeyManager;

import okhttp3.tls.HandshakeCertificates;
import okhttp3.tls.HeldCertificate;

/**
 * The pins are matched against the chain that vouches for the server's leaf certificate, never against any other
 * certificate the server presented. That chain is the one the platform trust manager validated or, where the
 * platform does not validate it or cannot be asked, the chain walked from the leaf by signature through the
 * presented certificates and the platform trust anchors. So a pin on a root the server does not present matches,
 * and a pinned certificate appended to a chain it did not sign does not.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
// the real handshake runs on the JDK TLS provider, as Conscrypt needs reflective access to java.net
// that the test JVM does not give
@ConscryptMode(ConscryptMode.Mode.OFF)
public class ValidatedChainPinningTest {
    private static final String HOST = "localhost";

    private PinningTestSupport.FakePinSource source;
    private HeldCertificate root;
    private HeldCertificate intermediate;
    private HeldCertificate leaf;
    private HeldCertificate otherRoot;
    private HeldCertificate otherIntermediate;
    private HeldCertificate otherLeaf;

    @Before
    public void setUp() {
        ApproovService.resetForTesting();
        ApproovPinningHostnameVerifier.resetWarnings();
        source = new PinningTestSupport.FakePinSource();
        root = new HeldCertificate.Builder().commonName("Root").certificateAuthority(1).build();
        intermediate = new HeldCertificate.Builder().commonName("Intermediate").certificateAuthority(0)
                .signedBy(root).build();
        leaf = new HeldCertificate.Builder().commonName(HOST).addSubjectAlternativeName(HOST)
                .signedBy(intermediate).build();
        otherRoot = new HeldCertificate.Builder().commonName("Other Root").certificateAuthority(1).build();
        otherIntermediate = new HeldCertificate.Builder().commonName("Other Intermediate").certificateAuthority(0)
                .signedBy(otherRoot).build();
        otherLeaf = new HeldCertificate.Builder().commonName(HOST).addSubjectAlternativeName(HOST)
                .signedBy(otherIntermediate).build();
    }

    @After
    public void tearDown() {
        ApproovService.resetForTesting();
        ApproovPinningHostnameVerifier.resetWarnings();
    }

    private void pins(String... pins) {
        source.set(HOST, list(pins));
    }

    private static Set<X509Certificate> anchors(HeldCertificate... roots) {
        Set<X509Certificate> anchors = new HashSet<>();
        for (HeldCertificate root : roots)
            anchors.add(root.certificate());
        return anchors;
    }

    // a verifier whose platform cannot validate a chain, with the trust anchors given
    private ApproovPinningHostnameVerifier walking(HeldCertificate... roots) {
        return new ApproovPinningHostnameVerifier((hostname, session) -> true,
                new ApproovPinningHostnameVerifier.PlatformTrust((presented, host) -> null, anchors(roots)), source);
    }

    // a verifier whose platform validates the chain as given
    private ApproovPinningHostnameVerifier validating(HeldCertificate... validated) {
        return new ApproovPinningHostnameVerifier((hostname, session) -> true,
                new ApproovPinningHostnameVerifier.PlatformTrust((presented, host) -> {
                    X509Certificate[] chain = new X509Certificate[validated.length];
                    for (int i = 0; i < validated.length; i++)
                        chain[i] = validated[i].certificate();
                    return Arrays.asList(chain);
                }, Collections.<X509Certificate>emptySet()), source);
    }

    @Test
    public void theIntermediatePinMatchesThePresentedChain() throws Exception {
        pins(pin(intermediate));
        assertTrue(walking(root).verify(HOST, presenting(leaf, intermediate)));
        pins(pin(leaf));
        assertTrue(walking(root).verify(HOST, presenting(leaf, intermediate)));
    }

    @Test
    public void aRootPinMatchesWhenTheServerDoesNotPresentTheRoot() throws Exception {
        pins(pin(root));
        assertTrue("the root is found among the trust anchors",
                walking(root).verify(HOST, presenting(leaf, intermediate)));
        assertTrue("the root is in the chain the platform validated",
                validating(leaf, intermediate, root).verify(HOST, presenting(leaf, intermediate)));
        assertFalse("the root is not an anchor and not presented",
                walking(otherRoot).verify(HOST, presenting(leaf, intermediate)));
    }

    @Test
    public void aPinnedCertificateAppendedToAnotherChainDoesNotMatch() throws Exception {
        pins(pin(intermediate));
        assertFalse(walking(root, otherRoot).verify(HOST, presenting(otherLeaf, otherIntermediate, intermediate)));
        assertFalse(walking(root, otherRoot).verify(HOST, presenting(otherLeaf, intermediate, otherIntermediate)));

        pins(pin(root));
        assertFalse(walking(otherRoot).verify(HOST, presenting(otherLeaf, otherIntermediate, root)));
        assertFalse("the platform validated the other chain",
                validating(otherLeaf, otherIntermediate, otherRoot)
                        .verify(HOST, presenting(otherLeaf, otherIntermediate, root, intermediate)));
    }

    @Test
    public void aCertificateThatIsNotACaCannotIssueTheLeaf() throws Exception {
        // a certificate for another domain, issued under the pinned intermediate, signs a leaf for the host
        HeldCertificate ownDomain = new HeldCertificate.Builder().commonName("other.example")
                .signedBy(intermediate).build();
        HeldCertificate forged = new HeldCertificate.Builder().commonName(HOST).signedBy(ownDomain).build();
        pins(pin(intermediate));
        assertFalse(walking(root).verify(HOST, presenting(forged, ownDomain, intermediate)));
    }

    @Test
    public void aChainThePlatformDoesNotTrustIsWalkedBySignature() throws Exception {
        ApproovPinningHostnameVerifier.PlatformTrust.ChainValidator untrusted = (presented, host) -> {
            throw new CertificateException("not trusted by the platform");
        };
        pins(pin(root));
        assertTrue(new ApproovPinningHostnameVerifier((hostname, session) -> true,
                new ApproovPinningHostnameVerifier.PlatformTrust(untrusted, anchors(root)), source)
                .verify(HOST, presenting(leaf, intermediate)));
        pins(pin(intermediate));
        assertFalse(new ApproovPinningHostnameVerifier((hostname, session) -> true,
                new ApproovPinningHostnameVerifier.PlatformTrust(untrusted, anchors(otherRoot)), source)
                .verify(HOST, presenting(otherLeaf, otherIntermediate, intermediate)));
    }

    @Test
    public void control_theDefaultPlatformTrustIsUsable() throws Exception {
        // the verifier made by each channel builder reads the platform trust without failing, whether or not the
        // platform can validate a chain in this environment
        List<X509Certificate> chain = ApproovPinningHostnameVerifier.PlatformTrust.platform()
                .vouchingChain(new X509Certificate[] {leaf.certificate(), intermediate.certificate()}, HOST);
        assertEquals(leaf.certificate(), chain.get(0));
        assertTrue(chain.contains(intermediate.certificate()));
    }

    @Test
    public void anAppendedPinnedCertificateIsRefusedAfterARealHandshake() throws Exception {
        ApproovPinningHostnameVerifier verifier = walking(root, otherRoot);

        // a server whose chain the client trusts, presenting a pinned certificate it was not issued under
        pins(pin(intermediate));
        assertFalse("a chain that does not vouch for the leaf through the pin was accepted",
                verifier.verify(HOST, handshake(otherLeaf, otherIntermediate, intermediate)));

        // the pin of the chain that issued the leaf matches
        pins(pin(otherIntermediate));
        assertTrue(verifier.verify(HOST, handshake(otherLeaf, otherIntermediate, intermediate)));
    }

    /**
     * Performs a TLS handshake with a local server that presents the given certificates as they are, the first
     * being the leaf whose key the server holds, so that a certificate the leaf was not issued under can be
     * appended. The client trusts both fixture roots.
     *
     * @param leaf is the leaf certificate of the server
     * @param more are the certificates presented after the leaf
     * @return the client session of the completed handshake
     */
    private SSLSession handshake(HeldCertificate leaf, HeldCertificate... more) throws Exception {
        SSLContext serverContext = SSLContext.getInstance("TLS");
        serverContext.init(new KeyManager[] {keyManager(leaf, more)}, null, null);
        SSLContext clientContext = new HandshakeCertificates.Builder()
                .addTrustedCertificate(root.certificate())
                .addTrustedCertificate(otherRoot.certificate())
                .build().sslContext();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try (SSLServerSocket server = (SSLServerSocket) serverContext.getServerSocketFactory()
                .createServerSocket(0, 1, InetAddress.getByName(HOST))) {
            Future<Void> accepted = executor.submit(() -> {
                try (SSLSocket socket = (SSLSocket) server.accept()) {
                    socket.startHandshake();
                    // wait for the client to close, so the handshake completes on both sides
                    socket.getInputStream().read();
                } catch (IOException e) {
                    // the client closed the connection
                }
                return null;
            });
            SSLSession session;
            try (SSLSocket client = (SSLSocket) clientContext.getSocketFactory()
                    .createSocket(InetAddress.getByName(HOST), server.getLocalPort())) {
                client.startHandshake();
                session = client.getSession();
            }
            accepted.get(10, TimeUnit.SECONDS);
            return session;
        } finally {
            executor.shutdownNow();
        }
    }

    // a key manager that presents the given certificates as they are, the first being the leaf
    private static X509ExtendedKeyManager keyManager(HeldCertificate leaf, HeldCertificate... more) {
        X509Certificate[] chain = new X509Certificate[more.length + 1];
        chain[0] = leaf.certificate();
        for (int i = 0; i < more.length; i++)
            chain[i + 1] = more[i].certificate();
        return new X509ExtendedKeyManager() {
            @Override
            public String[] getClientAliases(String keyType, Principal[] issuers) {
                return null;
            }

            @Override
            public String chooseClientAlias(String[] keyType, Principal[] issuers, Socket socket) {
                return null;
            }

            @Override
            public String[] getServerAliases(String keyType, Principal[] issuers) {
                return new String[] {"server"};
            }

            @Override
            public String chooseServerAlias(String keyType, Principal[] issuers, Socket socket) {
                return "server";
            }

            @Override
            public String chooseEngineServerAlias(String keyType, Principal[] issuers, SSLEngine engine) {
                return "server";
            }

            @Override
            public X509Certificate[] getCertificateChain(String alias) {
                return chain;
            }

            @Override
            public PrivateKey getPrivateKey(String alias) {
                return leaf.keyPair().getPrivate();
            }
        };
    }
}
