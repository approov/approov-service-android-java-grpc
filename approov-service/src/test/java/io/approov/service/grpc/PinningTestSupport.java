package io.approov.service.grpc;

import org.robolectric.shadows.ShadowLog;

import java.security.MessageDigest;
import java.security.Principal;
import java.security.cert.Certificate;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSession;
import javax.net.ssl.SSLSessionContext;

import okhttp3.tls.HeldCertificate;

/**
 * Shared fixtures for the pinning tests. They need no Approov SDK: the verifier is given the protection state and
 * the pin set directly, and the platform trust as a chain validator.
 */
final class PinningTestSupport {
    // the tag the pinning verifier logs with
    static final String TAG = "ApproovPinVerifier";

    // a pin no fixture certificate matches
    static final String WRONG_PIN = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";

    private PinningTestSupport() {
    }

    /**
     * A pin source whose protection state and pin set the test sets. It counts the pin set reads, and fails a read
     * with the given exception if one is set.
     */
    static final class FakePinSource implements ApproovPinningHostnameVerifier.PinSource {
        boolean protectionEnabled = true;
        Map<String, List<String>> pins = new HashMap<>();
        RuntimeException failure;
        int reads;

        @Override
        public boolean isProtectionEnabled() {
            return protectionEnabled;
        }

        @Override
        public Map<String, List<String>> pinSet() {
            reads++;
            if (failure != null)
                throw failure;
            return pins;
        }

        // sets the pin set from alternating keys and pin lists
        FakePinSource set(Object... keysAndPins) {
            Map<String, List<String>> map = new HashMap<>();
            for (int i = 0; i < keysAndPins.length; i += 2) {
                @SuppressWarnings("unchecked")
                List<String> list = (List<String>) keysAndPins[i + 1];
                map.put((String) keysAndPins[i], list);
            }
            pins = map;
            return this;
        }
    }

    static List<String> list(String... pins) {
        return new ArrayList<>(Arrays.asList(pins));
    }

    // the Approov public-key-sha256 pin of a certificate
    static String pin(HeldCertificate certificate) throws Exception {
        return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256")
                .digest(certificate.certificate().getPublicKey().getEncoded()));
    }

    // a platform trust that validates the chain as presented
    static ApproovPinningHostnameVerifier.PlatformTrust asPresented() {
        return new ApproovPinningHostnameVerifier.PlatformTrust((presented, host) -> Arrays.asList(presented),
                Collections.<X509Certificate>emptySet());
    }

    // a verifier whose delegate accepts every host and whose platform validates the chain as presented
    static ApproovPinningHostnameVerifier verifier(FakePinSource source) {
        return new ApproovPinningHostnameVerifier((hostname, session) -> true, asPresented(), source);
    }

    // the lines the pinning verifier logged at the given level
    static List<String> logged(int type) {
        List<String> lines = new ArrayList<>();
        for (ShadowLog.LogItem item : ShadowLog.getLogs()) {
            if (TAG.equals(item.tag) && (item.type == type))
                lines.add(item.msg);
        }
        return lines;
    }

    // the lines any tag logged at the given level
    static List<String> loggedByAny(int type) {
        List<String> lines = new ArrayList<>();
        for (ShadowLog.LogItem item : ShadowLog.getLogs()) {
            if (item.type == type)
                lines.add(item.tag + ": " + item.msg);
        }
        return lines;
    }

    // a session that presents the given certificates, leaf first
    static SSLSession presenting(HeldCertificate... chain) {
        Certificate[] certificates = new Certificate[chain.length];
        for (int i = 0; i < chain.length; i++)
            certificates[i] = chain[i].certificate();
        return new FakeSession(certificates, null);
    }

    // a session whose peer certificates cannot be read
    static SSLSession unverified() {
        return new FakeSession(null, new SSLPeerUnverifiedException("peer not verified"));
    }

    /**
     * A session that only gives its peer certificates.
     */
    private static final class FakeSession implements SSLSession {
        private final Certificate[] peer;
        private final SSLPeerUnverifiedException failure;

        FakeSession(Certificate[] peer, SSLPeerUnverifiedException failure) {
            this.peer = peer;
            this.failure = failure;
        }

        @Override
        public Certificate[] getPeerCertificates() throws SSLPeerUnverifiedException {
            if (failure != null)
                throw failure;
            return peer.clone();
        }

        @Override
        public byte[] getId() {
            return new byte[0];
        }

        @Override
        public SSLSessionContext getSessionContext() {
            return null;
        }

        @Override
        public long getCreationTime() {
            return 0;
        }

        @Override
        public long getLastAccessedTime() {
            return 0;
        }

        @Override
        public void invalidate() {
        }

        @Override
        public boolean isValid() {
            return true;
        }

        @Override
        public void putValue(String name, Object value) {
        }

        @Override
        public Object getValue(String name) {
            return null;
        }

        @Override
        public void removeValue(String name) {
        }

        @Override
        public String[] getValueNames() {
            return new String[0];
        }

        @Override
        public Certificate[] getLocalCertificates() {
            return null;
        }

        @Override
        @SuppressWarnings("deprecation")
        public javax.security.cert.X509Certificate[] getPeerCertificateChain() throws SSLPeerUnverifiedException {
            throw new SSLPeerUnverifiedException("not supported");
        }

        @Override
        public Principal getPeerPrincipal() throws SSLPeerUnverifiedException {
            throw new SSLPeerUnverifiedException("not supported");
        }

        @Override
        public Principal getLocalPrincipal() {
            return null;
        }

        @Override
        public String getCipherSuite() {
            return "";
        }

        @Override
        public String getProtocol() {
            return "";
        }

        @Override
        public String getPeerHost() {
            return null;
        }

        @Override
        public int getPeerPort() {
            return -1;
        }

        @Override
        public int getPacketBufferSize() {
            return 0;
        }

        @Override
        public int getApplicationBufferSize() {
            return 0;
        }
    }
}
