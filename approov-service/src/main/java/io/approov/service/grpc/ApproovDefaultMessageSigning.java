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

import android.util.Base64;

import com.criticalblue.approovsdk.Approov;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import io.approov.util.grpc.http.sfv.ByteSequenceItem;
import io.approov.util.grpc.http.sfv.Dictionary;
import io.approov.util.grpc.http.sfv.ListElement;
import io.approov.util.grpc.sig.ComponentProvider;
import io.approov.util.grpc.sig.SignatureBaseBuilder;
import io.approov.util.grpc.sig.SignatureParameters;
import io.approov.util.grpc.tink.subtle.EllipticCurves;
import io.grpc.Metadata;

/**
 * ApproovDefaultMessageSigning is a service mutator that adds HTTP message signatures (RFC 9421) to the gRPC
 * calls Approov protects. Install it with ApproovService.setServiceMutator after configuring a default
 * factory, and optionally factories for individual hosts:
 * <pre>
 * ApproovService.setServiceMutator(new ApproovDefaultMessageSigning().setDefaultFactory(
 *         ApproovDefaultMessageSigning.generateDefaultSignatureParametersFactory()));
 * </pre>
 * Every call carrying the Approov token header is signed after all the other changes Approov makes, so that
 * the signature covers what is sent. The Signature and Signature-Input headers are added to the call metadata
 * in place. It makes the standard decisions of the interface defaults; use combined(ApproovServiceMutator) to
 * get a signer that makes other decisions, or subclass it.
 * <p>
 * The default factory produces the install signature (ECDSA P-256 with a per app installation key held in
 * the device secure hardware), and setUseInstallAndAccountMessageSigning adds the account signature
 * (HMAC-SHA256 with the account key) as a second member of the same Signature and Signature-Input headers.
 * A signature that cannot be produced is omitted and the call proceeds with the other one, or unsigned, since
 * your backend API is the enforcement point. A gRPC call has no body that the interceptor can read, so no body
 * digest is produced. The only failures that abort a call are configuration errors: a body digest configured
 * as required, or an unsupported signature algorithm.
 */
public class ApproovDefaultMessageSigning implements ApproovServiceMutator {
    // logging tag
    private static final String TAG = "ApproovMsgSign";

    // the SHA-256 digest algorithm, used for body digests
    public static final String DIGEST_SHA256 = "sha-256";

    // the SHA-512 digest algorithm, used for body digests
    public static final String DIGEST_SHA512 = "sha-512";

    // the ECDSA P-256 with SHA-256 algorithm, used when signing with the install private key
    public static final String ALG_ES256 = "ecdsa-p256-sha256";

    // the HMAC with SHA-256 algorithm, used when signing with the account signing key
    public static final String ALG_HS256 = "hmac-sha256";

    // the Signature dictionary member name for the install message signature
    public static final String SIG_ID_INSTALL = "install";

    // the Signature dictionary member name for the account message signature
    public static final String SIG_ID_ACCOUNT = "account";

    // the default port of a gRPC call over TLS, which the signed authority leaves out
    private static final int DEFAULT_PORT = 443;

    // the factory used for every host without a factory of its own, or null to sign nothing, which is
    // volatile as it is read on the call threads; protected so that subclasses can read and set it
    protected volatile SignatureParametersFactory defaultFactory;

    // factories for individual hosts, keyed by the lowercase host name with a port only if it is not the
    // default port; protected so that subclasses can read and change them
    protected final Map<String, SignatureParametersFactory> hostFactories = new ConcurrentHashMap<>();

    // true once a missing install signature, a missing account signature, and a call left unsigned for want
    // of any signature have been logged at a visible level, after which they are logged at debug level
    private static final AtomicBoolean installMissingLogged = new AtomicBoolean();
    private static final AtomicBoolean accountMissingLogged = new AtomicBoolean();
    private static final AtomicBoolean unsignedLogged = new AtomicBoolean();

    // clears the once per process flags of the missing signature logs
    static void resetMissingSignatureLogsForTesting() {
        installMissingLogged.set(false);
        accountMissingLogged.set(false);
        unsignedLogged.set(false);
    }

    // the mutator whose decisions the signer makes, or null for the interface default decisions
    private final ApproovServiceMutator decisions;

    /**
     * Constructs a message signing service mutator with no factory, so that nothing is signed until a
     * default factory or a host factory is set. Install it with ApproovService.setServiceMutator.
     */
    public ApproovDefaultMessageSigning() {
        decisions = null;
    }

    /**
     * Constructs a message signing service mutator with no factory that makes the decisions of another
     * mutator, such as ApproovServiceMutator.ALWAYS_PROCEED or your own. Every decision hook calls the hook of
     * that mutator. The processed request hook calls the processed request hook of that mutator first and
     * then signs the result, so that the signature covers any change that mutator makes. Nothing is signed
     * until a default factory or a host factory is set. Apps use combined(ApproovServiceMutator) to get a
     * signer.
     *
     * @param decisions is the mutator whose decisions are to be made
     * @throws IllegalArgumentException if decisions is null
     */
    ApproovDefaultMessageSigning(ApproovServiceMutator decisions) {
        if (decisions == null)
            throw new IllegalArgumentException("decisions must not be null");
        this.decisions = decisions;
    }

    /**
     * Gets a new message signing service mutator that adds both the install and the account signature to
     * every call carrying the Approov token header, and makes the decisions of the given mutator, such as
     * ApproovServiceMutator.CLOSE_FAILURE, ApproovServiceMutator.ALWAYS_PROCEED or your own. A signature that
     * cannot be produced is left out and the call goes ahead with the other one, or unsigned. Install it
     * with ApproovService.setServiceMutator.
     *
     * @param decisions is the mutator whose decisions are to be made
     * @return a new signer with the default factory set to sign with both signatures
     * @throws IllegalArgumentException if decisions is null
     */
    public static ApproovDefaultMessageSigning combined(ApproovServiceMutator decisions) {
        return new ApproovDefaultMessageSigning(decisions).setDefaultFactory(
                generateDefaultSignatureParametersFactory().setUseInstallAndAccountMessageSigning());
    }

    /**
     * Gets a new message signing service mutator that adds both the install and the account signature and
     * makes the ApproovServiceMutator.DEFAULT decisions. See combined(ApproovServiceMutator).
     *
     * @return a new signer with the default factory set to sign with both signatures
     */
    public static ApproovDefaultMessageSigning combined() {
        return combined(ApproovServiceMutator.DEFAULT);
    }

    @Override
    public String toString() {
        if (decisions == null)
            return "ApproovDefaultMessageSigning";
        return "ApproovDefaultMessageSigning(" + describe(decisions) + ")";
    }

    /**
     * Describes a service mutator for logging without letting an exception from its toString escape.
     *
     * @param mutator is the mutator to be described
     * @return the description of the mutator
     */
    private static String describe(ApproovServiceMutator mutator) {
        try {
            return String.valueOf(mutator);
        } catch (RuntimeException e) {
            return mutator.getClass().getName();
        }
    }

    /**
     * Gets the mutator whose decisions the signer makes.
     *
     * @return the mutator given to the constructor, or CLOSE_FAILURE, whose decisions are the interface
     * defaults, for the signer constructed with no argument
     */
    private ApproovServiceMutator decisions() {
        return (decisions != null) ? decisions : ApproovServiceMutator.CLOSE_FAILURE;
    }

    @Override
    public void handlePrecheckResult(Approov.TokenFetchResult approovResults) throws ApproovException {
        decisions().handlePrecheckResult(approovResults);
    }

    @Override
    public void handleFetchTokenResult(Approov.TokenFetchResult approovResults) throws ApproovException {
        decisions().handleFetchTokenResult(approovResults);
    }

    @Override
    public void handleFetchSecureStringResult(Approov.TokenFetchResult approovResults, String operation, String key)
            throws ApproovException {
        decisions().handleFetchSecureStringResult(approovResults, operation, key);
    }

    @Override
    public void handleFetchCustomJWTResult(Approov.TokenFetchResult approovResults) throws ApproovException {
        decisions().handleFetchCustomJWTResult(approovResults);
    }

    @Override
    public boolean handleInterceptorShouldProcessRequest(ApproovRequest request) throws ApproovException {
        return decisions().handleInterceptorShouldProcessRequest(request);
    }

    @Override
    public boolean handleInterceptorFetchTokenResult(Approov.TokenFetchResult approovResults, String url)
            throws ApproovException {
        return decisions().handleInterceptorFetchTokenResult(approovResults, url);
    }

    @Override
    public boolean handleInterceptorHeaderSubstitutionResult(Approov.TokenFetchResult approovResults, String header)
            throws ApproovException {
        return decisions().handleInterceptorHeaderSubstitutionResult(approovResults, header);
    }

    @Override
    public boolean handlePinningShouldProcessRequest(String hostname) {
        return decisions().handlePinningShouldProcessRequest(hostname);
    }

    /**
     * Sets the factory used for every host without a factory of its own.
     *
     * @param factory is the factory to be used, or null to sign nothing for such hosts
     * @return this signer
     */
    public ApproovDefaultMessageSigning setDefaultFactory(SignatureParametersFactory factory) {
        this.defaultFactory = factory;
        return this;
    }

    /**
     * Sets the factory used for calls to one host instead of the default factory. The host name is matched
     * without regard to case. A host name without a port, or with the default port 443, applies to every
     * call to the host that has no factory for its own port, while a host name with another port, such as
     * "api.example.com:8443", applies only to calls on that port.
     *
     * @param hostName is the host name, optionally followed by ":" and a port
     * @param factory is the factory for the host, or null to use the default factory again
     * @return this signer
     * @throws IllegalArgumentException if hostName is null
     */
    public ApproovDefaultMessageSigning putHostFactory(String hostName, SignatureParametersFactory factory) {
        if (hostName == null)
            throw new IllegalArgumentException("hostName must not be null");
        String key = hostFactoryKey(hostName);
        if (factory == null)
            hostFactories.remove(key);
        else
            hostFactories.put(key, factory);
        return this;
    }

    /**
     * Gets the key of a host factory from the name it is set for, which is the name in lowercase without any
     * trailing dot of the host and without the default port.
     *
     * @param hostName is the host name, optionally followed by ":" and a port
     * @return the key of the host factory
     */
    private static String hostFactoryKey(String hostName) {
        String name = hostName;
        String suffix = ":" + DEFAULT_PORT;
        int colons = name.length() - name.replace(":", "").length();
        if (name.endsWith(suffix) && ((colons == 1) || name.endsWith("]" + suffix)))
            name = name.substring(0, name.length() - suffix.length());
        return ApproovService.normalizeHost(name);
    }

    /**
     * Selects the factory for a call, which is the factory for its host and port if there is one, then the
     * factory for its host, and otherwise the default factory.
     *
     * @param provider is the component provider for the call
     * @return the factory, or null if none applies
     */
    private SignatureParametersFactory factoryFor(ApproovGRPCComponentProvider provider) {
        String host = ApproovService.normalizeHost(provider.getHost());
        SignatureParametersFactory factory = null;
        int port = provider.getPort();
        if ((port != -1) && (port != DEFAULT_PORT))
            factory = hostFactories.get(host + ":" + port);
        if (factory == null)
            factory = hostFactories.get(host);
        return (factory != null) ? factory : defaultFactory;
    }

    /**
     * Builds the signature parameters for a call from the factory for its host, or the default factory.
     * A subclass may override this to choose or adjust the parameters per call.
     *
     * @param provider is the component provider for the call
     * @param changes is the mutations applied to the call by Approov
     * @return the signature parameters, or null if the call is not to be signed
     * @throws RequiredBodyDigestException if a body digest configured as required cannot be generated
     */
    protected SignatureParameters buildSignatureParameters(ApproovGRPCComponentProvider provider,
            ApproovRequestMutations changes) {
        SignatureParametersFactory factory = factoryFor(provider);
        if (factory == null)
            return null;
        return factory.buildSignatureParameters(provider, changes);
    }

    /**
     * Signs the call, if it carries the Approov token header, with the signatures configured for its host.
     * This is called by the interceptor after all the other changes Approov makes to the call. The processed
     * request hook of the mutator whose decisions the signer makes is called first, so that the signature
     * covers any change it makes. The signature headers are added to the metadata of the request that hook
     * returns, or of the request given if it returns null. gRPC sends the metadata of the call, so a
     * mutator must change that metadata in place for its changes to be sent and signed.
     *
     * @param request is the call to sign, whose metadata is changed in place
     * @param changes is the mutations applied to the call by Approov
     * @return the signed request, or the request as the decisions left it if it is not signed
     * @throws ApproovException if a body digest configured as required cannot be generated, with the
     * RequiredBodyDigestException as its cause, or a configured signature algorithm is not supported, or the
     * processed request hook of the decisions throws one
     */
    @Override
    public ApproovRequest handleInterceptorProcessedRequest(ApproovRequest request, ApproovRequestMutations changes)
            throws ApproovException {
        // the decisions make their changes before signing, and an exception they throw is theirs rather than a
        // signing decision, so it is called outside the try below
        ApproovRequest processed = decisions().handleInterceptorProcessedRequest(request, changes);
        if (processed == null) {
            // gRPC changes the metadata in place, so the call is still signed
            processed = request;
        }
        try {
            return sign(processed, changes);
        } catch (ApproovException e) {
            // the signing decisions keep their own type rather than being reported as a failing mutator hook
            throw ApproovService.standardDecision(e);
        }
    }

    /**
     * Signs a call that the Approov interceptor has protected. The metadata is only changed if the call
     * carries the Approov token header and a factory applies to its host. Any failure other than a
     * configuration error leaves the call unsigned.
     *
     * @param request is the call as the Approov interceptor and the service mutator left it
     * @param changes is the protection the Approov interceptor applied to it
     * @return the request, with the signature headers added to its metadata if it is signed
     * @throws ApproovException if a body digest configured as required cannot be generated, with the
     * RequiredBodyDigestException as its cause, or a signature algorithm is unsupported
     */
    private ApproovRequest sign(ApproovRequest request, ApproovRequestMutations changes) throws ApproovException {
        // any failure other than the configuration errors, including a RuntimeException from the SDK, from a
        // custom factory or from building the headers, leaves the call unsigned
        try {
            return signOrFail(request, changes);
        } catch (RequiredBodyDigestException e) {
            throw new ApproovException(e.getMessage(), e);
        } catch (RuntimeException e) {
            ApproovLog.e(TAG, "Message signing: failed to add the signatures, proceeding unsigned: " + e);
            return request;
        }
    }

    /**
     * Signs a call, throwing any RuntimeException for sign to handle.
     *
     * @param request is the call as the Approov interceptor and the service mutator left it
     * @param changes is the protection the Approov interceptor applied to it
     * @return the request, with the signature headers added to its metadata if it is signed
     * @throws RequiredBodyDigestException if a body digest configured as required cannot be generated
     * @throws ApproovException if a signature algorithm is unsupported
     */
    private ApproovRequest signOrFail(ApproovRequest request, ApproovRequestMutations changes)
            throws ApproovException {
        if ((changes == null) || (changes.getTokenHeaderKey() == null)) {
            // the call doesn't have an Approov token header, so we don't need to sign it
            return request;
        }
        ApproovGRPCComponentProvider provider = new ApproovGRPCComponentProvider(request);
        SignatureParametersFactory factory = factoryFor(provider);

        // build the signature parameters, which only aborts the call if a body digest configured as required
        // cannot be generated, while any other failure (including from a custom factory) leaves the call
        // unsigned as the backend is the enforcement point
        SignatureParameters params;
        try {
            params = buildSignatureParameters(provider, changes);
        } catch (RequiredBodyDigestException e) {
            throw e;
        } catch (Exception e) {
            ApproovLog.e(TAG, "Message signing: failed to build signature parameters, proceeding unsigned: " + e);
            return request;
        }
        if (params == null) {
            // no signature is to be added to the call
            return request;
        }

        // determine the algorithms to sign with, which is a single algorithm if the factory sets one
        // explicitly on the parameters, or otherwise the algorithms configured on the factory (by default
        // the install signature only)
        List<String> algs;
        if (params.getAlg() != null) {
            algs = Collections.singletonList(params.getAlg());
        } else {
            // a factory with no algorithm enabled throws IllegalStateException here, which leaves the call
            // unsigned
            try {
                algs = (factory != null) ? factory.getAlgs() : Collections.singletonList(ALG_ES256);
            } catch (RuntimeException e) {
                ApproovLog.e(TAG, "Message signing: no usable algorithm, proceeding unsigned: " + e);
                return request;
            }
            if ((algs == null) || algs.isEmpty()) {
                ApproovLog.e(TAG, "Message signing: no usable algorithm, proceeding unsigned: empty algorithm list");
                return request;
            }
        }
        for (String alg : algs) {
            // an unsupported algorithm is a configuration error and aborts the call
            if (!ALG_ES256.equals(alg) && !ALG_HS256.equals(alg))
                throw new ApproovException("Message signing: Unsupported algorithm identifier: " + alg);
        }

        // generate a signature per algorithm over the same covered components, each with its own signature
        // base since the base includes the algorithm
        Map<String, ListElement<?>> signatures = new LinkedHashMap<>();
        Map<String, ListElement<?>> signatureInputs = new LinkedHashMap<>();
        Map<String, String> messages = new LinkedHashMap<>();
        // the reason each signature that could not be produced is missing, by signature identifier
        Map<String, String> missing = new LinkedHashMap<>();
        for (String alg : algs) {
            SignatureParameters algParams = new SignatureParameters(params).setAlg(alg);
            // apply the params to get the message, leaving the call unsigned if this fails; WARNING never log
            // the message as it contains an Approov token which provides access to your API
            String message;
            try {
                message = new SignatureBaseBuilder(algParams, provider).createSignatureBase();
            } catch (Exception e) {
                ApproovLog.e(TAG, "Message signing: failed to build the signature base, proceeding unsigned: " + e);
                return request;
            }
            String sigId = ALG_ES256.equals(alg) ? SIG_ID_INSTALL : SIG_ID_ACCOUNT;
            byte[] signature = ALG_ES256.equals(alg) ? installSignature(message, missing)
                    : accountSignature(message, missing);
            if (signature == null) {
                // this signature could not be produced so we proceed with any other
                continue;
            }
            signatures.put(sigId, ByteSequenceItem.valueOf(signature));
            signatureInputs.put(sigId, algParams.toComponentValue());
            messages.put(sigId, message);
        }
        if (signatures.isEmpty()) {
            StringBuilder line = new StringBuilder("Message signing: no signature produced, proceeding unsigned");
            for (Map.Entry<String, String> entry : missing.entrySet())
                line.append(": ").append(entry.getKey()).append(" signature ").append(entry.getValue());
            if (unsignedLogged.compareAndSet(false, true))
                ApproovLog.e(TAG, line.toString());
            else
                ApproovLog.d(TAG, line.toString());
            return request;
        }
        for (Map.Entry<String, String> entry : missing.entrySet()) {
            String line = "Message signing: " + entry.getKey() + " signature " + entry.getValue()
                    + ", signed without it";
            AtomicBoolean logged = SIG_ID_INSTALL.equals(entry.getKey()) ? installMissingLogged : accountMissingLogged;
            if (logged.compareAndSet(false, true))
                ApproovLog.w(TAG, line);
            else
                ApproovLog.d(TAG, line);
        }

        // each signature is a Byte Sequence member of the same Signature and Signature-Input dictionaries,
        // serialized as colon delimited base64 (for example install=:<base64>:)
        String sigHeader = Dictionary.valueOf(signatures).serialize();
        String sigInputHeader = Dictionary.valueOf(signatureInputs).serialize();

        // add the headers to the metadata, removing any existing values first so that a call signed again
        // does not send duplicate header lines
        Metadata headers = provider.getRequest().getHeaders();
        replaceMetadata(headers, "Signature", sigHeader);
        replaceMetadata(headers, "Signature-Input", sigInputHeader);
        headers.removeAll(Metadata.Key.of("Signature-Base-Digest", Metadata.ASCII_STRING_MARSHALLER));
        if (params.isDebugMode()) {
            try {
                MessageDigest digestBuilder = MessageDigest.getInstance("SHA-256");
                Map<String, ListElement<?>> digests = new LinkedHashMap<>();
                for (Map.Entry<String, String> entry : messages.entrySet()) {
                    digestBuilder.reset();
                    byte[] digest = digestBuilder.digest(entry.getValue().getBytes(StandardCharsets.UTF_8));
                    digests.put(entry.getKey(), ByteSequenceItem.valueOf(digest));
                }
                replaceMetadata(headers, "Signature-Base-Digest", Dictionary.valueOf(digests).serialize());
            } catch (NoSuchAlgorithmException e) {
                ApproovLog.d(TAG, "Message signing: digest algorithm unavailable, no debug entry: " + e);
            }
        }
        return provider.getRequest();
    }

    /**
     * Replaces any existing values of an ASCII header in the metadata with a single value.
     *
     * @param headers is the metadata to be changed
     * @param name is the header name
     * @param value is the value of the header
     */
    private static void replaceMetadata(Metadata headers, String name, String value) {
        Metadata.Key<String> key = Metadata.Key.of(name, Metadata.ASCII_STRING_MARSHALLER);
        headers.removeAll(key);
        headers.put(key, value);
    }

    /**
     * Decodes a base64 signature from the SDK.
     *
     * @param base64 is the base64 encoded signature
     * @return the decoded bytes
     * @throws IllegalArgumentException if the value is not base64
     */
    private static byte[] decodeBase64(String base64) {
        byte[] decoded = Base64.decode(base64, Base64.NO_WRAP);
        if (decoded == null)
            throw new IllegalArgumentException("no decoded value");
        return decoded;
    }

    /**
     * Produces the install message signature over the given message as the raw 64 byte r||s value that
     * ecdsa-p256-sha256 requires.
     *
     * @param message is the signature base
     * @param missing receives the reason if the signature is not available
     * @return the signature bytes, or null if not available
     */
    private static byte[] installSignature(String message, Map<String, String> missing) {
        String base64;
        try {
            base64 = ApproovService.getInstallMessageSignature(message);
        } catch (RuntimeException e) {
            missing.put(SIG_ID_INSTALL, "unavailable: " + e);
            return null;
        }
        if ((base64 == null) || base64.isEmpty()) {
            missing.put(SIG_ID_INSTALL, "unavailable");
            return null;
        }
        byte[] signature;
        try {
            signature = decodeBase64(base64);
        } catch (Exception e) {
            missing.put(SIG_ID_INSTALL, "not base64: " + e);
            return null;
        }
        // decode the signature from ASN.1 DER format
        try {
            return es256DerToRaw(signature);
        } catch (Exception e) {
            missing.put(SIG_ID_INSTALL, "not ASN.1 DER ES256: " + e);
            return null;
        }
    }

    /**
     * Converts an ASN.1 DER encoded ECDSA P-256 signature, as the SDK returns the install message signature,
     * to the raw 64 byte r||s form that ecdsa-p256-sha256 requires. Only the canonical DER encoding of the
     * result is accepted, since the Tink conversion does not check that r and s fit in 32 bytes.
     *
     * @param der is the DER encoded signature
     * @return the raw r||s signature
     * @throws IllegalArgumentException if der is not a canonical DER ES256 signature
     */
    static byte[] es256DerToRaw(byte[] der) {
        byte[] raw;
        byte[] canonical;
        try {
            raw = EllipticCurves.ecdsaDer2Ieee(der, 64);
            canonical = EllipticCurves.ecdsaIeee2Der(raw);
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new IllegalArgumentException("Not an ASN.1 DER ES256 signature: " + e, e);
        }
        if (!Arrays.equals(canonical, der))
            throw new IllegalArgumentException("Not an ASN.1 DER ES256 signature: integer exceeds 32 bytes");
        return raw;
    }

    /**
     * Produces the account message signature over the given message, which may not be available as the
     * account key is only delivered on a successful attestation.
     *
     * @param message is the signature base
     * @param missing receives the reason if the signature is not available
     * @return the signature bytes, or null if not available
     */
    private static byte[] accountSignature(String message, Map<String, String> missing) {
        String base64;
        try {
            base64 = ApproovService.getAccountMessageSignature(message);
        } catch (RuntimeException e) {
            missing.put(SIG_ID_ACCOUNT, "unavailable: " + e);
            return null;
        }
        if ((base64 == null) || base64.isEmpty()) {
            missing.put(SIG_ID_ACCOUNT, "unavailable");
            return null;
        }
        try {
            return decodeBase64(base64);
        } catch (Exception e) {
            missing.put(SIG_ID_ACCOUNT, "not base64: " + e);
            return null;
        }
    }

    /**
     * Generates a default SignatureParametersFactory with predefined settings.
     *
     * @return a new instance of SignatureParametersFactory
     */
    public static SignatureParametersFactory generateDefaultSignatureParametersFactory() {
        return generateDefaultSignatureParametersFactory(null);
    }

    /**
     * Generates a default SignatureParametersFactory with optional base parameters. The default signs
     * "@method" and "@target-uri", the Approov token and trace ID headers, and the Authorization header when
     * present, with the install signature. No body digest is configured, as a gRPC call has no body that the
     * interceptor can read.
     *
     * @param baseParametersOverride is the base parameters to be used, or null to use the defaults
     * @return a new instance of SignatureParametersFactory
     */
    public static SignatureParametersFactory generateDefaultSignatureParametersFactory(
            SignatureParameters baseParametersOverride) {
        // default expiry seconds - must encompass worst case request retry time and clock skew
        long defaultExpiresLifetime = 15;
        SignatureParameters baseParameters;
        if (baseParametersOverride != null) {
            baseParameters = baseParametersOverride;
        } else {
            baseParameters = new SignatureParameters()
                    .addComponentIdentifier(ComponentProvider.DC_METHOD)
                    .addComponentIdentifier(ComponentProvider.DC_TARGET_URI);
        }
        return new SignatureParametersFactory()
                .setBaseParameters(baseParameters)
                .setUseInstallMessageSigning()
                .setAddCreated(true)
                .setExpiresLifetime(defaultExpiresLifetime)
                .setAddApproovTokenHeader(true)
                .setAddApproovTraceIDHeader(true)
                .addOptionalHeaders("Authorization");
    }

    // SignatureParametersFactory creates the SignatureParameters for each call from its configured settings
    public static class SignatureParametersFactory {
        // the base parameters that are copied for every new message signature, initially empty so that a
        // bare factory is safe to use
        protected SignatureParameters baseParameters = new SignatureParameters();

        // the algorithm to use for body digests, or null if no body digest is to be used
        protected String bodyDigestAlgorithm;

        // true if a body digest is required, which fails every call as a gRPC call has no body that the
        // interceptor can read
        protected boolean bodyDigestRequired;

        // true to produce the install message signature (ECDSA P-256 with the per installation key)
        protected boolean useInstallMessageSigning = true;

        // true to produce the account message signature (HMAC-SHA256 with the account key), so that by
        // default a bare factory produces the install signature only
        protected boolean useAccountMessageSigning = false;

        // true to add the "created" timestamp field to the signature parameters
        protected boolean addCreated;

        // the expiration lifetime in seconds, where the "expires" field is only added if this is >0
        protected long expiresLifetime;

        // true to add the Approov token header to the signature parameters, which is strongly advised
        protected boolean addApproovTokenHeader;

        // true to add any Approov TraceID header to the signature parameters
        protected boolean addApproovTraceIDHeader;

        // the headers to add to the message signature if they are present in the call (headers that are
        // always required should be added to the base parameters), initially empty so that a bare factory
        // is safe to use
        protected List<String> optionalHeaders = new ArrayList<>();

        /**
         * Sets the base parameters for the factory, which are copied for every new message signature.
         *
         * @param baseParameters is the base parameters to be used
         * @return this factory for method chaining
         */
        public SignatureParametersFactory setBaseParameters(SignatureParameters baseParameters) {
            this.baseParameters = baseParameters;
            return this;
        }

        /**
         * Sets the body digest configuration for the factory. Note that a gRPC call has no body that the
         * interceptor can read, so a body digest is never generated, and a body digest configured as
         * required fails every call that is to be signed.
         *
         * @param bodyDigestAlgorithm is the digest algorithm to use, or null to disable body digests
         * @param required is true if the body digest is required
         * @return this factory for method chaining
         * @throws IllegalArgumentException if an unsupported algorithm is specified
         */
        public SignatureParametersFactory setBodyDigestConfig(String bodyDigestAlgorithm, boolean required) {
            if (bodyDigestAlgorithm == null) {
                required = false;
            } else if (!bodyDigestAlgorithm.equals(DIGEST_SHA256)
                    && !bodyDigestAlgorithm.equals(DIGEST_SHA512)) {
                throw new IllegalArgumentException("Unsupported body digest algorithm: " + bodyDigestAlgorithm);
            }
            this.bodyDigestAlgorithm = bodyDigestAlgorithm;
            this.bodyDigestRequired = required;
            return this;
        }

        /**
         * Sets the factory to produce only the install message signature. This is the default of a newly
         * constructed factory and of generateDefaultSignatureParametersFactory().
         *
         * @return this factory for method chaining
         */
        public SignatureParametersFactory setUseInstallMessageSigning() {
            this.useInstallMessageSigning = true;
            this.useAccountMessageSigning = false;
            return this;
        }

        /**
         * Sets the factory to produce only the account message signature.
         *
         * @return this factory for method chaining
         */
        public SignatureParametersFactory setUseAccountMessageSigning() {
            this.useInstallMessageSigning = false;
            this.useAccountMessageSigning = true;
            return this;
        }

        /**
         * Sets the factory to produce both the install and the account message signatures, as the members
         * "install" and "account" of the same Signature and Signature-Input headers over the same covered
         * components.
         *
         * @return this factory for method chaining
         */
        public SignatureParametersFactory setUseInstallAndAccountMessageSigning() {
            this.useInstallMessageSigning = true;
            this.useAccountMessageSigning = true;
            return this;
        }

        /**
         * Gets the signature algorithms configured on this factory, in the order the signatures are emitted.
         *
         * @return the algorithm identifiers
         * @throws IllegalStateException if neither signature is enabled
         */
        public List<String> getAlgs() {
            List<String> algs = new ArrayList<>(2);
            if (useInstallMessageSigning)
                algs.add(ALG_ES256);
            if (useAccountMessageSigning)
                algs.add(ALG_HS256);
            if (algs.isEmpty())
                throw new IllegalStateException("No message signing algorithm is enabled");
            return algs;
        }

        /**
         * Sets whether the "created" field should be added to the signature parameters, which holds the
         * time the call was signed, from ApproovService.getServerAdjustedCurrentTimeMS() so that it agrees
         * with the backend's clock.
         *
         * @param addCreated is true to add the "created" field
         * @return this factory for method chaining
         */
        public SignatureParametersFactory setAddCreated(boolean addCreated) {
            this.addCreated = addCreated;
            return this;
        }

        /**
         * Sets the expiration lifetime for the signature parameters. Only a value >0 causes the "expires"
         * field to be added, which holds the timestamp when the message signature expires, equal to the
         * signing time from ApproovService.getServerAdjustedCurrentTimeMS() plus the expiration lifetime.
         *
         * @param expiresLifetime is the expiration lifetime in seconds, or <=0 to add no expiration
         * @return this factory for method chaining
         */
        public SignatureParametersFactory setExpiresLifetime(long expiresLifetime) {
            this.expiresLifetime = expiresLifetime;
            return this;
        }

        /**
         * Sets whether the Approov token header should be added to the signature parameters.
         *
         * @param addApproovTokenHeader is true to add the Approov token header
         * @return this factory for method chaining
         */
        public SignatureParametersFactory setAddApproovTokenHeader(boolean addApproovTokenHeader) {
            this.addApproovTokenHeader = addApproovTokenHeader;
            return this;
        }

        /**
         * Sets whether the optional Approov TraceID header should be added to the signature parameters.
         *
         * @param addApproovTraceIDHeader is true to add the Approov TraceID header
         * @return this factory for method chaining
         */
        public SignatureParametersFactory setAddApproovTraceIDHeader(boolean addApproovTraceIDHeader) {
            this.addApproovTraceIDHeader = addApproovTraceIDHeader;
            return this;
        }

        /**
         * Adds optional headers to the signature parameters. A header configured as optional is added to
         * the generated SignatureParameters if the call includes it, and is otherwise ignored.
         *
         * @param headers is the headers to be added
         * @return this factory for method chaining
         */
        public SignatureParametersFactory addOptionalHeaders(String... headers) {
            if (this.optionalHeaders == null) {
                this.optionalHeaders = new ArrayList<>(Arrays.asList(headers));
            } else {
                this.optionalHeaders.addAll(Arrays.asList(headers));
            }
            return this;
        }

        /**
         * Generates a body digest for the call if possible. A gRPC call has no body that the interceptor can
         * read, so this always returns false and a required body digest fails the call.
         *
         * @return true if the body digest was generated, false otherwise
         */
        protected boolean generateBodyDigest() {
            return false;
        }

        /**
         * Builds the signature parameters for a given call from this factory's settings. A null result means
         * the call is not signed. To choose or adjust the parameters per call, override
         * ApproovDefaultMessageSigning.buildSignatureParameters instead. Note that the algorithms are taken
         * from the factory for the call's host, unless the parameters set an algorithm themselves.
         *
         * @param provider is the component provider for the call
         * @param changes is the mutations applied to the call by Approov
         * @return the generated SignatureParameters
         * @throws RequiredBodyDigestException if a body digest configured as required cannot be generated
         */
        protected SignatureParameters buildSignatureParameters(ApproovGRPCComponentProvider provider,
                ApproovRequestMutations changes) {
            // the algorithm is left unset so that one signature per configured algorithm is produced over
            // these same parameters, while a subclass may set an explicit algorithm for a single signature
            SignatureParameters requestParameters = new SignatureParameters(baseParameters);
            if (addCreated || (expiresLifetime > 0)) {
                long currentTime = ApproovService.signatureTimeMillis() / 1000;
                if (addCreated) {
                    requestParameters.setCreated(currentTime);
                }
                if (expiresLifetime > 0) {
                    requestParameters.setExpires(currentTime + expiresLifetime);
                }
            }
            if (addApproovTokenHeader && (changes.getTokenHeaderKey() != null)) {
                requestParameters.addComponentIdentifier(changes.getTokenHeaderKey());
            }
            if (addApproovTraceIDHeader && (changes.getTraceIDHeaderKey() != null)) {
                requestParameters.addComponentIdentifier(changes.getTraceIDHeaderKey());
            }
            if (optionalHeaders != null) {
                for (String headerName : optionalHeaders) {
                    if (provider.hasField(headerName)) {
                        requestParameters.addComponentIdentifier(headerName);
                    }
                }
            }
            if (bodyDigestAlgorithm != null) {
                if (!generateBodyDigest() && bodyDigestRequired) {
                    throw new RequiredBodyDigestException("Message signing: required body digest not generated");
                }
            }
            return requestParameters;
        }
    }

    // RequiredBodyDigestException is thrown if a body digest configured as required cannot be generated, which
    // aborts the call: the call fails with an ApproovException that has it as its cause
    public static class RequiredBodyDigestException extends IllegalStateException {
        /**
         * Constructs an exception due to a required body digest that cannot be generated.
         *
         * @param message is the basic information about the exception cause
         */
        public RequiredBodyDigestException(String message) {
            super(message);
        }
    }

    // ApproovGRPCComponentProvider implements the ComponentProvider interface for gRPC calls. A gRPC call is
    // always a POST over https to the authority of the channel, with the RPC path "/package.Service/Method"
    // as its path, no query and no body that the interceptor can read. Fields are read from the call metadata.
    protected static final class ApproovGRPCComponentProvider implements ComponentProvider {
        // the call being signed
        private ApproovRequest request;

        /**
         * Constructs a component provider for a call.
         *
         * @param request is the call to be wrapped
         */
        ApproovGRPCComponentProvider(ApproovRequest request) {
            this.request = request;
        }

        /**
         * Gets the call being signed.
         *
         * @return the call
         */
        public ApproovRequest getRequest() {
            return request;
        }

        /**
         * Sets the call being signed.
         *
         * @param request is the new call
         */
        public void setRequest(ApproovRequest request) {
            this.request = request;
        }

        /**
         * Gets the host of the call in lowercase, without any port, which is used with the port to select a
         * host factory.
         *
         * @return the host of the call
         */
        String getHost() {
            String host = request.getHostname();
            return (host == null) ? "" : host.toLowerCase(Locale.ROOT);
        }

        /**
         * Gets the port of the call.
         *
         * @return the port, or -1 if not known
         */
        int getPort() {
            return request.getPort();
        }

        @Override
        public String getMethod() {
            return "POST";
        }

        /**
         * Gets the @authority derived component, which is the lowercase host followed by the port only if it
         * is known and is not the default port 443.
         *
         * @return the authority of the call
         */
        @Override
        public String getAuthority() {
            int port = request.getPort();
            if ((port != -1) && (port != DEFAULT_PORT))
                return getHost() + ":" + port;
            return getHost();
        }

        @Override
        public String getScheme() {
            return "https";
        }

        /**
         * Gets the @target-uri derived component, which is "https://", the authority and the RPC path.
         *
         * @return the target URI of the call
         */
        @Override
        public String getTargetUri() {
            return "https://" + getAuthority() + getPath();
        }

        /**
         * Gets the @request-target derived component, which is the RPC path as a gRPC call has no query.
         *
         * @return the request target of the call
         */
        @Override
        public String getRequestTarget() {
            return getPath();
        }

        @Override
        public String getPath() {
            String path = request.getPath();
            return (path == null) ? "" : path;
        }

        /**
         * Gets the @query derived component, which is "?" alone as a gRPC call has no query.
         *
         * @return the query of the call
         */
        @Override
        public String getQuery() {
            return "?";
        }

        /**
         * Gets the @query-param derived component, which a gRPC call never has.
         *
         * @param name is the encoded name of the query parameter
         * @return never returns
         * @throws IllegalArgumentException always, as a gRPC call has no query
         */
        @Override
        public String getQueryParam(String name) {
            throw new IllegalArgumentException("Could not find query parameter named " + name);
        }

        @Override
        public String getStatus() {
            throw new IllegalStateException("Only requests are supported");
        }

        @Override
        public boolean hasField(String name) {
            return request.getHeaders().containsKey(Metadata.Key.of(name, Metadata.ASCII_STRING_MARSHALLER));
        }

        @Override
        public String getField(String name) {
            Iterable<String> values = request.getHeaders().getAll(Metadata.Key.of(name, Metadata.ASCII_STRING_MARSHALLER));
            if (values == null) {
                return null;
            }
            List<String> list = new ArrayList<>();
            for (String value : values) {
                list.add(value);
            }
            return ComponentProvider.combineFieldValues(list);
        }

        @Override
        public boolean hasBody() {
            return false;
        }
    }
}
