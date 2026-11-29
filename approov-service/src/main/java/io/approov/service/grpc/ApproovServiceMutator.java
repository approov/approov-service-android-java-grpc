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

import com.criticalblue.approovsdk.Approov;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.grpc.Metadata;

/**
 * ApproovServiceMutator provides an interface for modifying the behavior of the ApproovService class by
 * overriding the default implementations of the defined callbacks. Opportunities to modify behavior are
 * offered at key points in the service and attestation flows. All the methods have default
 * implementations, so an implementing class need only override the methods it is interested in.
 * <p>
 * Two standard mutators are provided. CLOSE_FAILURE, whose decisions are also the interface defaults,
 * aborts a call on a token fetch failure other than NO_APPROOV_SERVICE. ALWAYS_PROCEED never aborts a
 * call, sending it with an empty token header (or the token fetch status, see
 * ApproovService.setUseApproovStatusIfNoToken) and leaving the backend to decide. DEFAULT is the mutator
 * in force until the app installs its own, which is CLOSE_FAILURE. Under both standard mutators a secure
 * string that cannot be obtained never aborts a call, and the placeholder is replaced by the fetch status.
 * Message signing is itself a mutator, ApproovDefaultMessageSigning.
 * <p>
 * This is the gRPC form of the mutator: a gRPC call carries no URL query string or accessible body at the
 * interceptor, so it has no query parameter substitution and works on the host, the RPC path and the
 * gRPC {@link io.grpc.Metadata} headers. A RuntimeException a hook throws is converted to an
 * ApproovException naming the hook, with the original as its cause, so that it fails the call instead of
 * the app.
 */
public interface ApproovServiceMutator {
    /**
     * Decisions that abort a call on a token fetch failure, which are also the interface defaults. A call
     * proceeds on SUCCESS and NO_APPROOV_SERVICE, UNKNOWN_URL and UNPROTECTED_URL get no Approov header, and
     * every other token fetch status throws an ApproovException subclass. A secure string is substituted on
     * SUCCESS, while any other secure string status is written in place of the placeholder and the call
     * proceeds.
     */
    ApproovServiceMutator CLOSE_FAILURE = new ApproovServiceMutator() {
        @Override
        public String toString() {
            return "ApproovServiceMutator.CLOSE_FAILURE";
        }
    };

    /**
     * Decisions that never abort a call. Every token fetch status except UNKNOWN_URL and UNPROTECTED_URL
     * proceeds with the token header (holding the token on SUCCESS, otherwise an empty token or the status)
     * and any trace header, and a secure string is only substituted on SUCCESS, any other status being
     * written in place of the placeholder.
     */
    ApproovServiceMutator ALWAYS_PROCEED = new ApproovServiceMutator() {
        @Override
        public String toString() {
            return "ApproovServiceMutator.ALWAYS_PROCEED";
        }

        @Override
        public boolean handleInterceptorFetchTokenResult(Approov.TokenFetchResult approovResults, String url) {
            switch (approovResults.getStatus()) {
                case UNKNOWN_URL:
                case UNPROTECTED_URL:
                    // continue without any headers for unprotected URLs
                    return false;
                default:
                    // SUCCESS adds the token, while any failure proceeds with an empty token header or the
                    // status in it
                    return true;
            }
        }
    };

    /**
     * The decisions in force until the app installs its own mutator, which are reinstated by
     * ApproovService.setServiceMutator(null). This is CLOSE_FAILURE, and an app that wants a fixed
     * behavior should name CLOSE_FAILURE or ALWAYS_PROCEED explicitly.
     */
    ApproovServiceMutator DEFAULT = CLOSE_FAILURE;

    /**
     * ApproovRequest stores information about a gRPC call being processed for Approov. A gRPC call carries
     * only a target host, the port of the channel, an (optional) RPC path of the form
     * "/package.Service/Method" and the call {@link io.grpc.Metadata} headers. The headers are changed in
     * place by the interceptor.
     */
    final class ApproovRequest {
        private final String hostname;
        private final int port;
        private final String path;
        private final Metadata headers;

        /**
         * Constructs a request with no known port.
         *
         * @param hostname the target host of the call
         * @param path the RPC path ("/package.Service/Method"), or null if not available
         * @param headers the call metadata headers, changed in place
         */
        public ApproovRequest(String hostname, String path, Metadata headers) {
            this(hostname, -1, path, headers);
        }

        /**
         * Constructs a request.
         *
         * @param hostname the target host of the call
         * @param port the port of the channel, or -1 if not known
         * @param path the RPC path ("/package.Service/Method"), or null if not available
         * @param headers the call metadata headers, changed in place
         */
        public ApproovRequest(String hostname, int port, String path, Metadata headers) {
            this.hostname = hostname;
            this.port = port;
            this.path = path;
            this.headers = headers;
        }

        /**
         * Gets the target host of the call.
         *
         * @return the host
         */
        public String getHostname() {
            return hostname;
        }

        /**
         * Gets the port of the channel.
         *
         * @return the port, or -1 if not known
         */
        public int getPort() {
            return port;
        }

        /**
         * Gets the RPC path of the call.
         *
         * @return the RPC path, or null if not available
         */
        public String getPath() {
            return path;
        }

        /**
         * Gets the metadata headers of the call, which are changed in place.
         *
         * @return the metadata headers
         */
        public Metadata getHeaders() {
            return headers;
        }
    }

    /**
     * Determines if a token fetch status is a network failure, meaning that the attestation could not be
     * performed because of the network rather than because of the app or device. These are NO_NETWORK,
     * POOR_NETWORK and MITM_DETECTED, which reports a fundamental TLS trust failure to the Approov cloud or
     * a captive portal.
     *
     * @param status is the token fetch status to classify
     * @return true if the status is a network failure, false otherwise
     */
    static boolean isNetworkFailure(Approov.TokenFetchStatus status) {
        switch (status) {
            case NO_NETWORK:
            case POOR_NETWORK:
            case MITM_DETECTED:
                return true;
            default:
                return false;
        }
    }

    /**
     * Decides how to handle the token fetch result from an ApproovService.precheck() operation.
     *
     * @param approovResults is the TokenFetchResult obtained by ApproovService.precheck()
     * @throws ApproovException if the result is a failure, as the implementation may either return taking
     * no action or throw an ApproovException encoding the cause of the failure
     */
    @SuppressWarnings("deprecation")
    default void handlePrecheckResult(Approov.TokenFetchResult approovResults) throws ApproovException {
        Approov.TokenFetchStatus status = approovResults.getStatus();
        String arc = approovResults.getARC();
        String rejectionReasons = approovResults.getRejectionReasons();
        if (isNetworkFailure(status))
            throw new ApproovNetworkException(status, "precheck: " + status.toString());
        switch (status) {
            case REJECTED:
                throw new ApproovRejectionException("precheck: " + status + ": " + arc + " " + rejectionReasons,
                        arc, rejectionReasons);
            case SUCCESS:
            case UNKNOWN_KEY:
                break;
            default:
                throw new ApproovFetchStatusException(status, "precheck: " + status.toString());
        }
    }

    /**
     * Decides how to handle the token fetch result from an ApproovService.fetchToken() operation.
     *
     * @param approovResults is the TokenFetchResult obtained by ApproovService.fetchToken()
     * @throws ApproovException if the result is a failure, as the implementation may either return taking
     * no action or throw an ApproovException encoding the cause of the failure
     */
    @SuppressWarnings("deprecation")
    default void handleFetchTokenResult(Approov.TokenFetchResult approovResults) throws ApproovException {
        Approov.TokenFetchStatus status = approovResults.getStatus();
        if (isNetworkFailure(status))
            throw new ApproovNetworkException(status, "fetchToken: " + status.toString());
        switch (status) {
            case SUCCESS:
                break;
            default:
                throw new ApproovFetchStatusException(status, "fetchToken: " + status.toString());
        }
    }

    /**
     * Decides how to handle the token fetch result from an ApproovService.fetchSecureString() operation.
     *
     * @param approovResults is the TokenFetchResult obtained by ApproovService.fetchSecureString()
     * @param operation is the operation type, "lookup" if an existing value was requested or "definition"
     * if a new value was being set
     * @param key is the secure string key
     * @throws ApproovException if the result is a failure, as the implementation may either return taking
     * no action or throw an ApproovException encoding the cause of the failure
     */
    @SuppressWarnings("deprecation")
    default void handleFetchSecureStringResult(Approov.TokenFetchResult approovResults, String operation, String key)
            throws ApproovException {
        Approov.TokenFetchStatus status = approovResults.getStatus();
        String arc = approovResults.getARC();
        String rejectionReasons = approovResults.getRejectionReasons();
        if (isNetworkFailure(status))
            throw new ApproovNetworkException(status,
                    "fetchSecureString " + operation + " for " + key + ": " + status.toString());
        switch (status) {
            case REJECTED:
                throw new ApproovRejectionException("fetchSecureString " + operation + " for " + key + ": "
                        + status + ": " + arc + " " + rejectionReasons, arc, rejectionReasons);
            case SUCCESS:
            case UNKNOWN_KEY:
                break;
            default:
                throw new ApproovFetchStatusException(status,
                        "fetchSecureString " + operation + " for " + key + ": " + status.toString());
        }
    }

    /**
     * Decides how to handle the token fetch result from an ApproovService.fetchCustomJWT() operation.
     *
     * @param approovResults is the TokenFetchResult obtained by ApproovService.fetchCustomJWT()
     * @throws ApproovException if the result is a failure, as the implementation may either return taking
     * no action or throw an ApproovException encoding the cause of the failure
     */
    @SuppressWarnings("deprecation")
    default void handleFetchCustomJWTResult(Approov.TokenFetchResult approovResults) throws ApproovException {
        Approov.TokenFetchStatus status = approovResults.getStatus();
        String arc = approovResults.getARC();
        String rejectionReasons = approovResults.getRejectionReasons();
        if (isNetworkFailure(status))
            throw new ApproovNetworkException(status, "fetchCustomJWT: " + status.toString());
        switch (status) {
            case REJECTED:
                throw new ApproovRejectionException("fetchCustomJWT: " + status + ": " + arc + " " + rejectionReasons,
                        arc, rejectionReasons);
            case SUCCESS:
                break;
            default:
                throw new ApproovFetchStatusException(status, "fetchCustomJWT: " + status.toString());
        }
    }

    /**
     * Decides whether a call should be processed in the interceptor or not. This is called at the start of
     * the interceptor processing. The default sends a call unchanged if "https://" + host + path matches
     * one of the exclusion URL regexs (see ApproovService.addExclusionURLRegex).
     *
     * @param request is the call being processed
     * @return true if the call should be processed by the Approov interceptor, false if it should be sent
     * unchanged
     * @throws ApproovException if an overriding implementation aborts the call
     */
    default boolean handleInterceptorShouldProcessRequest(ApproovRequest request) throws ApproovException {
        if (request == null)
            throw ApproovService.standardDecision(new ApproovException(
                    "handleInterceptorShouldProcessRequest: null request"));
        String urlString;
        String path = request.getPath();
        if ((path != null) && !path.isEmpty()) {
            urlString = "https://" + request.getHostname() + path;
        } else {
            urlString = request.getHostname();
        }
        for (Pattern pattern : ApproovService.getExclusionURLRegexs().values()) {
            Matcher matcher = pattern.matcher(urlString);
            if (matcher.find()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Decides how to handle the token fetch result from a call to Approov.fetchApproovTokenAndWait() from
     * within the interceptor. The default proceeds on SUCCESS, adding the token header, and on
     * NO_APPROOV_SERVICE, with an empty token header (or the status, see setUseApproovStatusIfNoToken).
     * UNKNOWN_URL and UNPROTECTED_URL proceed with no Approov headers. The network failures (see
     * isNetworkFailure) throw ApproovNetworkException, unless the status is used in the token header, in
     * which case they proceed with it, and every other status throws ApproovFetchStatusException.
     * <p>
     * The result decides the Approov headers and the processed request hook, never the secure strings,
     * which are only substituted for SUCCESS and UNPROTECTED_URL. Note that for a failure on a host that is
     * not in the SDK pin set the call is sent untouched whatever this returns, unless the implementation
     * throws its own exception.
     *
     * @param approovResults is the TokenFetchResult from Approov
     * @param url is the host for which the token was requested
     * @return true if the call should proceed with the Approov headers its status allows, false if it
     * should proceed without any Approov headers
     * @throws ApproovException if the call is to be aborted
     */
    @SuppressWarnings("deprecation")
    default boolean handleInterceptorFetchTokenResult(Approov.TokenFetchResult approovResults, String url)
            throws ApproovException {
        Approov.TokenFetchStatus status = approovResults.getStatus();
        switch (status) {
            case SUCCESS:
            case NO_APPROOV_SERVICE:
                // NO_APPROOV_SERVICE proceeds with an empty token header (or the status) and any trace ID, as
                // evidence that Approov processing occurred
                return true;
            case UNKNOWN_URL:
            case UNPROTECTED_URL:
                // no Approov headers, as an UNKNOWN_URL host is not added to Approov and an UNPROTECTED_URL
                // host is a secrets-only API that needs no token
                return false;
            default:
                String message = "Approov token fetch for " + url + ": " + status;
                if (isNetworkFailure(status)) {
                    // a network failure proceeds if the status is to be sent in the token header instead
                    if (ApproovService.getUseApproovStatusIfNoToken())
                        return true;
                    throw ApproovService.standardDecision(new ApproovNetworkException(status, message));
                }
                throw ApproovService.standardDecision(new ApproovFetchStatusException(status, message));
        }
    }

    /**
     * Decides how to handle the secure string fetch result while substituting headers from within the
     * interceptor. This is called once per header being processed for substitution, and only for a call
     * to a token-protected or secrets-only API. The default substitutes the header on SUCCESS and skips it
     * on any other status, with the call proceeding. When the call proceeds without a secure string, the
     * fetch status name replaces the placeholder after any required prefix, such as "X-Api-Key: REJECTED".
     * A value that is not a secure string key (UNKNOWN_KEY) is left as the app wrote it.
     *
     * @param approovResults is the TokenFetchResult from Approov
     * @param header is the header being substituted
     * @return true if substitution should proceed, false if it should be skipped
     * @throws ApproovException if an overriding implementation aborts the call, which the default never
     * does
     */
    default boolean handleInterceptorHeaderSubstitutionResult(Approov.TokenFetchResult approovResults, String header)
            throws ApproovException {
        return approovResults.getStatus() == Approov.TokenFetchStatus.SUCCESS;
    }

    /**
     * Called after Approov has processed a call, allowing further changes, such as message signing. gRPC
     * changes the metadata in place.
     *
     * @param request is the processed call
     * @param changes is the mutations applied to the call by Approov
     * @return the request, which carries the same Metadata instance
     * @throws ApproovException if an overriding implementation aborts the call
     */
    default ApproovRequest handleInterceptorProcessedRequest(ApproovRequest request, ApproovRequestMutations changes)
            throws ApproovException {
        // no further changes to the request are required
        return request;
    }

    /**
     * Decides whether certificate pinning should be applied to a connection to a host or not. The gRPC
     * package does not call this: it always checks the pins of an Approov API domain.
     *
     * @param hostname the host being connected to
     * @return true if pinning should be applied, false to skip it
     */
    default boolean handlePinningShouldProcessRequest(String hostname) {
        // by default do not skip pinning for any connection
        return true;
    }
}
