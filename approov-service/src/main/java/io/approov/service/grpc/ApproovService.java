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

import android.content.Context;

import com.criticalblue.approovsdk.Approov;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import io.grpc.Metadata;

// ApproovService provides a mediation layer to the Approov SDK itself
public class ApproovService {
    /** logging tag */
    private static final String TAG = "ApproovService";

    /** default header that will be added to Approov enabled requests */
    private static final String APPROOV_TOKEN_HEADER = "Approov-Token";

    /** default prefix to be added before the Approov token by default */
    private static final String APPROOV_TOKEN_PREFIX = "";

    /** default header that will be used to carry the optional Approov trace ID */
    private static final String APPROOV_TRACE_ID_HEADER = "Approov-TraceID";

    /** true if the Approov SDK initialized okay */
    private static boolean initialized = false;

    /** Initialization configuration string. NOTE this must only ever be written to ONCE since Approov SDK can only
     * be initialized once */
    private static String approovConfigString = null;

    /** the ARC of the most recent fetch made by this layer, or empty if none */
    private static String lastARC = "";

    /** lock held while a token binding value is set and its token fetched, as the SDK holds one value */
    private static final Object BINDING_LOCK = new Object();

    /** header to be used to send Approov tokens */
    private static String approovTokenHeader = APPROOV_TOKEN_HEADER;

    /** any prefix String to be added before the transmitted Approov token */
    private static String approovTokenPrefix = APPROOV_TOKEN_PREFIX;

    /** any header to be used for binding in Approov tokens or null if not set */
    private static String bindingHeader = null;

    /** header to be used to send the optional Approov trace ID, or null if disabled */
    private static String approovTraceIDHeader = APPROOV_TRACE_ID_HEADER;

    /** true if the fetch status string should be injected into the token header when no real token is available */
    private static boolean useApproovStatusIfNoToken = false;

    /** the active service mutator, used to override default decision/processing behavior */
    private static ApproovServiceMutator serviceMutator = ApproovServiceMutator.DEFAULT;

    /** map of headers that should have their values substituted for secure strings, mapped to their required
     * prefixes */
    private static final Map<String, String> substitutionHeaders;
    static {
        substitutionHeaders = new HashMap<>();
    }

    /** map of URL regexs that should be excluded from any Approov protection, mapped to the compiled pattern */
    private static final Map<String, Pattern> exclusionURLRegexs;
    static {
        exclusionURLRegexs = new HashMap<>();
    }

    /** Private constructor to prevent instantiation as this is a static only class */
    private ApproovService() {}

    /**
     * Initializes the Approov service with an account configuration and an optional comment. Every
     * non-empty config is passed to the Approov SDK with the comment exactly as given, as the SDK is the
     * only judge of a repeat call: the same config returns, while a config that is not valid or that is
     * different from the one in use throws, and the exception reaches the caller with the state of the
     * service layer unchanged. An empty config enables bypass mode, where requests are sent without Approov
     * protection, unless Approov protection is already enabled, in which case it is ignored. Each successful
     * call resets the service layer configuration, including the service mutator, to its defaults.
     *
     * @param context the Application context
     * @param config the configuration string, or empty for bypass mode with no SDK initialization
     * @param comment the comment string, or null for no comment; it is passed to the SDK unchanged
     * @throws IllegalArgumentException if the context or config is null, or the SDK rejects the config
     * @throws IllegalStateException if the SDK is already initialized with a different config
     */
    public static synchronized void initialize(Context context, String config, String comment) {
        if (context == null)
            throw new IllegalArgumentException("initialize: null context");
        if (config == null)
            throw new IllegalArgumentException("config must not be null; pass \"\" for bypass mode");

        if (config.isEmpty()) {
            if (isApproovProtectionEnabled()) {
                // an empty config never downgrades active Approov protection and is not passed to the SDK
                ApproovLog.i(TAG, "initialize: empty config ignored, Approov protection already enabled");
            } else {
                ApproovLog.i(TAG, "initialize: bypass mode, Approov protection not active");
                resetConfiguration();
                initialized = true;
                approovConfigString = "";
            }
            return;
        }

        // pass every non-empty config to the SDK with the comment exactly as given; any exception the SDK
        // throws reaches the caller with the state untouched
        boolean newlyInitialized;
        try {
            newlyInitialized = Approov.initialize(context.getApplicationContext(), config, "auto", comment);
        } catch (RuntimeException e) {
            ApproovLog.e(TAG, "initialize: Approov SDK failed: " + e);
            throw e;
        }
        boolean protectionWasEnabled = isApproovProtectionEnabled();
        resetConfiguration();
        initialized = true;
        approovConfigString = config;
        if (newlyInitialized)
            ApproovLog.i(TAG, "initialize: Approov protection enabled");
        else
            ApproovLog.d(TAG, "initialize: Approov SDK already initialized with the same config and comment");
        if (!protectionWasEnabled) {
            try {
                Approov.setUserProperty("approov-service-grpc/" + BuildConfig.APPROOV_SERVICE_VERSION);
            } catch (RuntimeException e) {
                // the property is diagnostic only and must not fail a successful initialization
                ApproovLog.e(TAG, "initialize: Approov user property not set: " + e);
            }
        }
    }

    /**
     * Initializes the Approov service with an account configuration.
     *
     * @param context the Application context
     * @param config the configuration string, or empty for no SDK initialization
     */
    public static void initialize(Context context, String config) {
        // default uses null comment
        initialize(context, config, null);
    }

    /**
     * Indicates whether the service layer has been initialized, bypass mode included.
     *
     * @return true if the service layer has been initialized, false otherwise
     */
    public static synchronized boolean isApproovServiceEnabled() {
        return initialized;
    }

    /**
     * Indicates whether Approov protection is enabled, that is the service layer was initialized with a
     * non-empty config. In bypass mode the service is enabled but protection is not.
     *
     * @return true if Approov protection is enabled, false otherwise
     */
    public static synchronized boolean isApproovProtectionEnabled() {
        return initialized && (approovConfigString != null) && !approovConfigString.isEmpty();
    }

    /**
     * Indicates whether the service layer has been initialized. This is the same as
     * isApproovServiceEnabled.
     *
     * @return true if the service layer has been initialized, false otherwise
     */
    public static synchronized boolean isInitialized() {
        return isApproovServiceEnabled();
    }

    /**
     * Indicates whether Approov protection is enabled. This is the same as isApproovProtectionEnabled.
     *
     * @return true if Approov protection is enabled, false otherwise
     */
    public static synchronized boolean isApproovEnabled() {
        return isApproovProtectionEnabled();
    }

    /**
     * Resets the service layer configuration to its defaults, as each successful initialize does.
     */
    private static synchronized void resetConfiguration() {
        lastARC = "";
        approovTokenHeader = APPROOV_TOKEN_HEADER;
        approovTokenPrefix = APPROOV_TOKEN_PREFIX;
        approovTraceIDHeader = APPROOV_TRACE_ID_HEADER;
        bindingHeader = null;
        useApproovStatusIfNoToken = false;
        serviceMutator = ApproovServiceMutator.DEFAULT;
        substitutionHeaders.clear();
        exclusionURLRegexs.clear();
    }

    /**
     * Resets the ApproovService state for testing.
     * This is a testing requirement and has no production use case.
     */
    static synchronized void resetForTesting() {
        resetConfiguration();
        initialized = false;
        approovConfigString = null;
        ApproovLog.setLevel(ApproovLogLevel.INFO);
    }

    /**
     * Fails a method that needs Approov protection when it is not enabled.
     *
     * @param method is the name of the method
     * @throws ApproovException if Approov protection is not enabled
     */
    private static void requireProtection(String method) throws ApproovException {
        if (!isApproovProtectionEnabled()) {
            ApproovLog.e(TAG, method + ": SDK not initialized");
            throw new ApproovException(method + ": SDK not initialized");
        }
    }

    /**
     * Records the ARC of a fetch result as the most recent one. An empty or null ARC clears the previous
     * value, as the ARC belongs to the last fetch.
     *
     * @param approovResults is the fetch result, or null if the fetch failed without a result
     */
    static synchronized void recordLastARC(Approov.TokenFetchResult approovResults) {
        String arc = (approovResults != null) ? approovResults.getARC() : null;
        lastARC = (arc != null) ? arc : "";
    }

    /**
     * Sets a custom service mutator that can override the default fail-closed interceptor behavior
     * and the default attestation-result handling. Passing null restores the default mutator.
     *
     * @param mutator the mutator to install, or null to restore the default behavior
     */
    public static synchronized void setServiceMutator(ApproovServiceMutator mutator) {
        ApproovLog.d(TAG, "setServiceMutator " + mutator);
        serviceMutator = (mutator == null) ? ApproovServiceMutator.DEFAULT : mutator;
    }

    /**
     * Gets the currently active service mutator.
     *
     * @return the active service mutator (never null)
     */
    public static synchronized ApproovServiceMutator getServiceMutator() {
        return serviceMutator;
    }

    /**
     * Sets the header that any optional Approov TraceID debug value is added on. By default the TraceID is
     * provided on "Approov-TraceID" if one is available.
     *
     * @param header is the header to place the Approov TraceID on, or null to disable the header
     */
    public static synchronized void setTraceIDHeader(String header) {
        ApproovLog.d(TAG, "setTraceIDHeader " + header);
        approovTraceIDHeader = header;
    }

    /**
     * Gets the header that is used to add the optional Approov TraceID.
     *
     * @return String of the header used for the Approov TraceID, or null if disabled
     */
    public static synchronized String getTraceIDHeader() {
        return approovTraceIDHeader;
    }

    /**
     * Sets the header that any optional Approov TraceID debug value is added on.
     *
     * @param header is the header to place the Approov TraceID on, or null to disable the header
     * @deprecated Use {@link #setTraceIDHeader(String)}.
     */
    @Deprecated
    public static void setApproovTraceIDHeader(String header) {
        setTraceIDHeader(header);
    }

    /**
     * Sets whether the Approov fetch status string should be injected into the token header when a
     * real Approov token cannot be obtained. This provides visibility to the backend into the reason
     * a token was unavailable.
     *
     * @param shouldUse true to inject the fetch status when no token is available
     */
    public static synchronized void setUseApproovStatusIfNoToken(boolean shouldUse) {
        ApproovLog.d(TAG, "setUseApproovStatusIfNoToken " + shouldUse);
        useApproovStatusIfNoToken = shouldUse;
    }

    /**
     * Gets whether the Approov fetch status string is injected into the token header when no real
     * token is available.
     *
     * @return true if the fetch status is injected when no token is available
     */
    public static synchronized boolean getUseApproovStatusIfNoToken() {
        return useApproovStatusIfNoToken;
    }

    /**
     * Adds an exclusion URL regular expression. Requests whose reconstructed URL matches the regex are
     * forwarded by the interceptor without any Approov request mutation (no token, trace ID, message
     * signing, or secure string substitution). Note that certificate pinning may still be applied.
     *
     * For gRPC, the reconstructed URL is "https://&lt;hostname&gt;&lt;path&gt;" when an RPC path is
     * available, otherwise the bare hostname.
     *
     * @param urlRegex the regular expression to add
     */
    public static synchronized void addExclusionURLRegex(String urlRegex) {
        if (urlRegex == null)
            return;
        try {
            Pattern pattern = Pattern.compile(urlRegex);
            exclusionURLRegexs.put(urlRegex, pattern);
            ApproovLog.d(TAG, "addExclusionURLRegex " + urlRegex);
        } catch (PatternSyntaxException e) {
            ApproovLog.e(TAG, "addExclusionURLRegex " + urlRegex + " rejected, exclusion NOT added: " + e.getMessage());
        }
    }

    /**
     * Removes an exclusion URL regular expression previously added using addExclusionURLRegex.
     *
     * @param urlRegex the regular expression to remove
     */
    public static synchronized void removeExclusionURLRegex(String urlRegex) {
        if (urlRegex == null)
            return;
        ApproovLog.d(TAG, "removeExclusionURLRegex " + urlRegex);
        exclusionURLRegexs.remove(urlRegex);
    }

    /**
     * Gets a copy of the map of exclusion URL regexes, mapped to their compiled patterns.
     *
     * @return a snapshot map of exclusion regex strings to compiled patterns
     */
    static synchronized Map<String, Pattern> getExclusionURLRegexs() {
        return new HashMap<>(exclusionURLRegexs);
    }

    /**
     * Sets the logging level of the service layer. ERROR writes errors only, WARNING adds warnings, INFO
     * (the default) adds information and DEBUG adds the debug lines, including the loggable token of each
     * request whose claims include the device ID. OFF writes nothing. The level may be set at any time and
     * is not reset by initialize. Debug logging enabled for the ApproovService tag, with
     * "adb shell setprop log.tag.ApproovService DEBUG", raises any level but OFF to DEBUG without a rebuild.
     * Note that the logging of the Approov SDK itself is not affected.
     *
     * @param level is the logging level to be used
     * @throws IllegalArgumentException if the level is null
     */
    public static void setLoggingLevel(ApproovLogLevel level) {
        if (level == null)
            throw new IllegalArgumentException("setLoggingLevel: null level");
        ApproovLog.setLevel(level);
        ApproovLog.d(TAG, "setLoggingLevel " + level);
    }

    /**
     * Sets a development key indicating that the app is a development version and it should
     * pass attestation even if the app is not registered or it is running on an emulator. The
     * development key value can be rotated at any point in the account if a version of the app
     * containing the development key is accidentally released. This is primarily
     * used for situations where the app package must be modified or resigned in
     * some way as part of the testing process.
     *
     * @param devKey is the development key to be used
     * @throws ApproovException if there was a problem
     */
    public static synchronized void setDevKey(String devKey) throws ApproovException {
        if (!isApproovEnabled()) {
            throw new ApproovException("setDevKey: SDK not initialized");
        }
        try {
            Approov.setDevKey(devKey);
            ApproovLog.d(TAG, "setDevKey");
        }
        catch (IllegalStateException e) {
            throw new ApproovException("IllegalState: " + e.getMessage());
        }
        catch (IllegalArgumentException e) {
            throw new ApproovException("IllegalArgument: " + e.getMessage());
        }
    }

    /**
     * Adds the name of a header which should be subject to secure strings substitution. This
     * means that if the header is present then the value will be used as a key to look up a
     * secure string value which will be substituted into the header value instead. This allows
     * easy migration to the use of secure strings. Note that this should be done on initialization
     * rather than for every request as it will require a new OkHttpClient to be built. A required
     * prefix may be specified to deal with cases such as the use of "Bearer " prefixed before values
     * in an authorization header.
     *
     * @param header is the header to be marked for substitution
     * @param requiredPrefix is any required prefix to the value being substituted or null if not required
     */
    public static synchronized void addSubstitutionHeader(String header, String requiredPrefix) {
        if (initialized) {
            ApproovLog.d(TAG, "addSubstitutionHeader " + header + ", " + requiredPrefix);
            if (requiredPrefix == null)
                substitutionHeaders.put(header, "");
            else
                substitutionHeaders.put(header, requiredPrefix);
        } else {
            ApproovLog.e(TAG, "addSubstitutionHeader ignored: service layer not initialized (header " + header + ")");
        }
    }

    /**
     * Removes a header previously added using addSubstitutionHeader.
     *
     * @param header is the header to be removed for substitution
     */
    public static synchronized void removeSubstitutionHeader(String header) {
        ApproovLog.d(TAG, "removeSubstitutionHeader " + header);
        substitutionHeaders.remove(header);
    }

    /**
     * Gets a copy of the map of substitution header names mapped to their required prefixes. A
     * snapshot is returned (taken under the class lock) so that request processing can iterate it
     * without risking a ConcurrentModificationException if initialize() clears the live map on
     * another thread.
     *
     * @return a snapshot map of substitution header names to required prefixes
     */
    static synchronized Map<String, String> getSubstitutionHeaders() {
        return new HashMap<>(substitutionHeaders);
    }

    /**
     * Performs a precheck to determine if the app will pass attestation. This requires secure
     * strings to be enabled for the account, although no strings need to be set up. This will
     * likely require network access so may take some time to complete. It may throw ApproovException
     * if the precheck fails or if there is some other problem. ApproovRejectionException is thrown
     * if the app has failed Approov checks or ApproovNetworkException for networking issues where a
     * user initiated retry of the operation should be allowed. An ApproovRejectionException may provide
     * additional information about the cause of the rejection.
     *
     * @throws ApproovException if there was a problem
     */
    public static void precheck() throws ApproovException {
        if (!isApproovEnabled()) {
            throw new ApproovException("precheck: SDK not initialized");
        }
        // try and fetch a non-existent secure string in order to check for a rejection
        Approov.TokenFetchResult approovResults;
        try {
            approovResults = Approov.fetchSecureStringAndWait("precheck-dummy-key", null);
            ApproovLog.d(TAG, "precheck: " + approovResults.getStatus().toString());
        }
        catch (IllegalStateException e) {
            throw new ApproovException("IllegalState: " + e.getMessage());
        }
        catch (IllegalArgumentException e) {
            throw new ApproovException("IllegalArgument: " + e.getMessage());
        }

        // route the returned Approov status through the active service mutator
        recordLastARC(approovResults);
        getServiceMutator().handlePrecheckResult(approovResults);
    }

    /**
     * Sets the header that the Approov token is added on, as well as an optional prefix String (such as
     * "Bearer "). By default the token is provided on "Approov-Token" with no prefix. Note that if no token
     * could be obtained and the service mutator lets the request proceed, then the header is sent with an
     * empty token after the prefix, or with the token fetch status if setUseApproovStatusIfNoToken is
     * enabled.
     *
     * @param header is the header to place the Approov token on, where null adds no token header
     * @param prefix is any prefix String for the Approov token header, or null for none
     */
    public static synchronized void setTokenHeader(String header, String prefix) {
        // a null header adds no token header at all, which is kept but never silent
        if (header == null)
            ApproovLog.w(TAG, "setTokenHeader: null header, no token header is added");
        else
            ApproovLog.d(TAG, "setTokenHeader " + header + ", " + prefix);
        approovTokenHeader = header;
        approovTokenPrefix = (prefix != null) ? prefix : APPROOV_TOKEN_PREFIX;
    }

    /**
     * Gets the header that is used to add the Approov token.
     *
     * @return String of the header used for the Approov token
     */
    public static synchronized String getTokenHeader() {
        return approovTokenHeader;
    }

    /**
     * Gets the prefix that is added before the Approov token in the header.
     *
     * @return String of the prefix added before the Approov token
     */
    public static synchronized String getTokenPrefix() {
        return approovTokenPrefix;
    }

    /**
     * Sets the header that the Approov token is added on, as well as an optional prefix String.
     *
     * @param header is the header to place the Approov token on
     * @param prefix is any prefix String for the Approov token header, or null for none
     * @deprecated Use {@link #setTokenHeader(String, String)}.
     */
    @Deprecated
    public static void setApproovHeader(String header, String prefix) {
        setTokenHeader(header, prefix);
    }

    /**
     * Gets the token header name and prefix together, so that a request never combines the header of one
     * configuration with the prefix of another if the app changes them while requests are in flight.
     *
     * @return a two element array of the header name and prefix
     */
    static synchronized String[] snapshotTokenHeader() {
        return new String[] { approovTokenHeader, approovTokenPrefix };
    }

    /**
     * Sets a binding header that must be present on all requests using the Approov service. A
     * header should be chosen whose value is unchanging for most requests (such as an
     * Authorization header). A hash of the header value is included in the issued Approov tokens
     * to bind them to the value. This may then be verified by the backend API integration. This
     * method should typically only be called once.
     *
     * @param header is the header to use for Approov token binding
     */
    public static synchronized void setBindingHeader(String header) {
        ApproovLog.d(TAG, "setBindingHeader " + header);
        bindingHeader = header;
    }

    /**
     * Gets any current binding header.
     *
     * @return binding header or null if not set
     */
    static synchronized String getBindingHeader() {
        return bindingHeader;
    }

    /**
     * Gets the current time in milliseconds since the epoch, adjusted by the offset between the device clock
     * and the clock of the Approov servers that the SDK learns at each attestation. Before the installation's
     * first attestation it is the device clock. Message signatures take their created and expires times from
     * it, so that a device whose clock is wrong still signs within the window your backend accepts.
     *
     * @return the current time in milliseconds since the epoch, adjusted to the Approov servers' clock
     * @throws ApproovException if Approov protection is not enabled or the SDK call fails
     */
    public static long getServerAdjustedCurrentTimeMS() throws ApproovException {
        requireProtection("getServerAdjustedCurrentTimeMS");
        try {
            return Approov.getServerAdjustedCurrentTimeMS();
        } catch (RuntimeException e) {
            ApproovLog.e(TAG, "getServerAdjustedCurrentTimeMS: " + e);
            throw new ApproovException(e);
        }
    }

    /**
     * Gets the time message signatures are stamped with, in milliseconds since the epoch: the server adjusted
     * time while protection is enabled, and the device clock otherwise. A signature is never left out for
     * want of it, so an SDK failure falls back to the device clock and is logged.
     *
     * @return the time for the created and expires signature parameters, in milliseconds since the epoch
     */
    static long signatureTimeMillis() {
        if (isApproovProtectionEnabled()) {
            try {
                return Approov.getServerAdjustedCurrentTimeMS();
            } catch (RuntimeException e) {
                ApproovLog.w(TAG, "Message signing: server adjusted time unavailable, using the device clock: " + e);
            }
        }
        return System.currentTimeMillis();
    }

    /**
     * Gets the device ID used by Approov to identify the particular device that the SDK is running on. Note
     * that different Approov apps on the same device will return a different ID. Moreover, the ID may be
     * changed by an uninstall and reinstall of the app.
     *
     * @return String of the device ID
     * @throws ApproovException if there was a problem
     */
    public static String getDeviceID() throws ApproovException {
        if (!isApproovEnabled()) {
            throw new ApproovException("getDeviceID: SDK not initialized");
        }
        try {
            String deviceID = Approov.getDeviceID();
            ApproovLog.d(TAG, "getDeviceID: " + deviceID);
            return deviceID;
        }
        catch (IllegalStateException e) {
            throw new ApproovException("IllegalState: " + e.getMessage());
        }
    }

    /**
     * Directly sets the data hash to be included in subsequently fetched Approov tokens. If the hash is
     * different from any previously set value then this will cause the next token fetch operation to
     * fetch a new token with the correct payload data hash. The hash appears in the
     * 'pay' claim of the Approov token as a base64 encoded string of the SHA256 hash of the
     * data. Note that the data is hashed locally and never sent to the Approov cloud service.
     *
     * @param data is the data to be hashed and set in the token
     * @throws ApproovException if there was a problem
     */
    public static void setDataHashInToken(String data) throws ApproovException {
        if (!isApproovEnabled()) {
            throw new ApproovException("setDataHashInToken: SDK not initialized");
        }
        try {
            Approov.setDataHashInToken(data);
            ApproovLog.d(TAG, "setDataHashInToken");
        }
        catch (IllegalStateException e) {
            throw new ApproovException("IllegalState: " + e.getMessage());
        }
        catch (IllegalArgumentException e) {
            throw new ApproovException("IllegalArgument: " + e.getMessage());
        }
    }

    /**
     * Performs an Approov token fetch for the given URL. This should be used in situations where it
     * is not possible to use the networking interception to add the token. This will
     * likely require network access so may take some time to complete. If the attestation fails
     * for any reason then an ApproovException is thrown. This will be ApproovNetworkException for
     * networking issues wher a user initiated retry of the operation should be allowed. Note that
     * the returned token should NEVER be cached by your app, you should call this function when
     * it is needed.
     *
     * @param url is the URL giving the domain for the token fetch
     * @return String of the fetched token
     * @throws ApproovException if there was a problem
     */
    public static String fetchToken(String url) throws ApproovException {
        if (!isApproovEnabled()) {
            throw new ApproovException("fetchToken: SDK not initialized");
        }
        // fetch the Approov token
        Approov.TokenFetchResult approovResults;
        try {
            approovResults = Approov.fetchApproovTokenAndWait(url);
            ApproovLog.d(TAG, "fetchToken: " + approovResults.getStatus().toString());
        }
        catch (IllegalStateException e) {
            throw new ApproovException("IllegalState: " + e.getMessage());
        }
        catch (IllegalArgumentException e) {
            throw new ApproovException("IllegalArgument: " + e.getMessage());
        }

        // route the returned Approov status through the active service mutator (throws on failure)
        recordLastARC(approovResults);
        getServiceMutator().handleFetchTokenResult(approovResults);
        // provide the Approov token result
        return approovResults.getToken();
    }

    /**
     * Gets the signature for the given message. This uses an account specific message signing key that is
     * transmitted to the SDK after a successful fetch if the facility is enabled for the account. Note
     * that if the attestation failed then the signing key provided is actually random so that the
     * signature will be incorrect. An Approov token should always be included in the message
     * being signed and sent alongside this signature to prevent replay attacks. If no signature is
     * available, because there has been no prior fetch or the feature is not enabled, then an
     * ApproovException is thrown.
     *
     * @param message is the message whose content is to be signed
     * @return String of the base64 encoded message signature
     * @throws ApproovException if there was a problem
     * @deprecated Use {@link #getAccountMessageSignature(String)} or
     *             {@link #getInstallMessageSignature(String)} instead.
     */
    @Deprecated
    public static String getMessageSignature(String message) throws ApproovException {
        if (messageSignatureDeprecationLogged.compareAndSet(false, true))
            ApproovLog.w(TAG, "getMessageSignature is deprecated: use getAccountMessageSignature");
        String signature = getAccountMessageSignature(message);
        if (signature == null)
            throw new ApproovException("getMessageSignature: no signature available");
        return signature;
    }

    // true once the deprecation warning of getMessageSignature has been logged
    private static final AtomicBoolean messageSignatureDeprecationLogged = new AtomicBoolean();

    /**
     * Gets the account message signature for the given message. This uses an account specific message
     * signing key that is transmitted to the SDK after a successful fetch if the facility is enabled
     * for the account. Returns null if no signature is available (no prior fetch, the feature is not
     * enabled, or the service layer is in bypass mode). Note that if the attestation failed then the
     * signing key provided is actually random so that the signature will be incorrect. An Approov
     * token should always be included in the message being signed and sent alongside this signature
     * to prevent replay attacks.
     *
     * @param message is the message whose content is to be signed
     * @return String of the base64 encoded message signature, or null if none is available
     */
    public static String getAccountMessageSignature(String message) {
        if (!isApproovEnabled()) {
            ApproovLog.e(TAG, "getAccountMessageSignature: SDK not initialized");
            return null;
        }
        ApproovLog.d(TAG, "getAccountMessageSignature");
        return Approov.getAccountMessageSignature(message);
    }

    /**
     * Gets the install message signature for the given message. This uses an install specific signing
     * key. Returns null if no signature is available (for example key pair generation is not supported
     * on the device) or if the service layer is in bypass mode. An Approov token containing the public
     * key should be included in the message being signed and sent alongside this signature.
     *
     * @param message is the message whose content is to be signed
     * @return String of the base64 encoded ASN.1 DER signature, or null if none is available
     */
    public static String getInstallMessageSignature(String message) {
        if (!isApproovEnabled()) {
            ApproovLog.e(TAG, "getInstallMessageSignature: SDK not initialized");
            return null;
        }
        ApproovLog.d(TAG, "getInstallMessageSignature");
        return Approov.getInstallMessageSignature(message);
    }

    /**
     * Fetches a secure string with the given key. If newDef is not null then a
     * secure string for the particular app instance may be defined. In this case the
     * new value is returned as the secure string. Use of an empty string for newDef removes
     * the string entry. Note that this call may require network transaction and thus may block
     * for some time, so should not be called from the UI thread. If the attestation fails
     * for any reason then an ApproovException is thrown. This will be ApproovRejectionException
     * if the app has failed Approov checks or ApproovNetworkException for networking issues where
     * a user initiated retry of the operation should be allowed. Note that the returned string
     * should NEVER be cached by your app, you should call this function when it is needed.
     *
     * @param key is the secure string key to be looked up
     * @param newDef is any new definition for the secure string, or null for lookup only
     * @return secure string (should not be cached by your app) or null if it was not defined
     * @throws ApproovException if there was a problem
     */
    public static String fetchSecureString(String key, String newDef) throws ApproovException {
        if (!isApproovEnabled()) {
            throw new ApproovException("fetchSecureString: SDK not initialized");
        }
        // determine the type of operation as the values themselves cannot be logged
        String type = "lookup";
        if (newDef != null)
            type = "definition";

        // fetch any secure string keyed by the value, catching any exceptions the SDK might throw
        Approov.TokenFetchResult approovResults;
        try {
            approovResults = Approov.fetchSecureStringAndWait(key, newDef);
            ApproovLog.d(TAG, "fetchSecureString " + type + ": " + key + ", " + approovResults.getStatus().toString());
        }
        catch (IllegalStateException e) {
            throw new ApproovException("IllegalState: " + e.getMessage());
        }
        catch (IllegalArgumentException e) {
            throw new ApproovException("IllegalArgument: " + e.getMessage());
        }

        // route the returned Approov status through the active service mutator (throws on failure)
        recordLastARC(approovResults);
        getServiceMutator().handleFetchSecureStringResult(approovResults, type, key);

        return approovResults.getSecureString();
    }

    /**
     * Fetches a custom JWT with the given payload. Note that this call will require network
     * transaction and thus will block for some time, so should not be called from the UI thread.
     * If the attestation fails for any reason then an IOException is thrown. This will be
     * ApproovRejectionException if the app has failed Approov checks or ApproovNetworkException
     * for networking issues where a user initiated retry of the operation should be allowed.
     *
     * @param payload is the marshaled JSON object for the claims to be included
     * @return custom JWT string
     * @throws ApproovException if there was a problem
     */
    public static String fetchCustomJWT(String payload) throws ApproovException {
        if (!isApproovEnabled()) {
            throw new ApproovException("fetchCustomJWT: SDK not initialized");
        }
        // fetch the custom JWT catching any exceptions the SDK might throw
        Approov.TokenFetchResult approovResults;
        try {
            approovResults = Approov.fetchCustomJWTAndWait(payload);
            ApproovLog.d(TAG, "fetchCustomJWT: " + approovResults.getStatus().toString());
        }
        catch (IllegalStateException e) {
            throw new ApproovException("IllegalState: " + e.getMessage());
        }
        catch (IllegalArgumentException e) {
            throw new ApproovException("IllegalArgument: " + e.getMessage());
        }

        // route the returned Approov status through the active service mutator (throws on failure)
        recordLastARC(approovResults);
        getServiceMutator().handleFetchCustomJWTResult(approovResults);

        return approovResults.getToken();
    }

    /**
     * Adds the Approov protection to the metadata of a gRPC call to the given host, as addApproov(host, -1,
     * path, headers) does.
     *
     * @param host the host for which to fetch the Approov token
     * @param path the RPC path ("/package.Service/Method") or null if unavailable
     * @param headers the metadata to which to add the Approov protection (mutated in place)
     * @throws ApproovException if the call is to be aborted
     */
    static void addApproov(String host, String path, Metadata headers) throws ApproovException {
        addApproov(host, -1, path, headers);
    }

    /**
     * Adds the Approov protection to the metadata of a gRPC call. A token is fetched for the host and the
     * protection its status allows is added: on a token-protected API (SUCCESS) the token and trace
     * headers, the secure strings and the changes of the processed request hook, such as message signatures;
     * on a secrets-only API (UNPROTECTED_URL) the secure strings only; and on a failure status that the
     * service mutator lets proceed, the token header with an empty token or the status and any trace header.
     * A failure for a host that is not an Approov API domain sends the call untouched. A secure string that
     * cannot be fetched has its status written in place of its placeholder. The metadata is mutated in
     * place.
     *
     * @param host the host for which to fetch the Approov token
     * @param port the port of the channel, or -1 if not known
     * @param path the RPC path ("/package.Service/Method") or null if unavailable
     * @param headers the metadata to which to add the Approov protection (mutated in place)
     * @throws ApproovException if the call is to be aborted
     */
    static void addApproov(String host, int port, String path, Metadata headers) throws ApproovException {
        addApproov(host, port, path, headers, true);
    }

    /**
     * Gets the URL for which the token of a call is fetched, which is "https://" and the host for a call
     * that uses TLS and "http://" and the host for a call that does not, followed by the port if it is known
     * and is not the default port of the scheme. The SDK gives BAD_URL for an http URL to an Approov API
     * domain.
     *
     * @param host the host of the call
     * @param port the port of the channel, or -1 if not known
     * @param tls true if the call uses TLS
     * @return the URL for the token fetch
     */
    static String tokenFetchURL(String host, int port, boolean tls) {
        int defaultPort = tls ? 443 : 80;
        StringBuilder url = new StringBuilder(tls ? "https://" : "http://").append(host);
        if ((port != -1) && (port != defaultPort))
            url.append(':').append(port);
        return url.toString();
    }

    /**
     * Adds the Approov protection to the metadata of a gRPC call, as addApproov(host, port, path, headers)
     * does for a call that uses TLS. A call that does not use TLS gets its token fetched for an http URL,
     * and it gets no Approov change whatever the result: no token or trace header, no secure string and no
     * processed request hook. It is aborted only if the service mutator throws. A call made before initialize,
     * or in bypass mode, is left unchanged.
     *
     * @param host the host for which to fetch the Approov token
     * @param port the port of the channel, or -1 if not known
     * @param path the RPC path ("/package.Service/Method") or null if unavailable
     * @param headers the metadata to which to add the Approov protection (mutated in place)
     * @param tls true if the call uses TLS
     * @throws ApproovException if the call is to be aborted
     */
    static void addApproov(String host, int port, String path, Metadata headers, boolean tls)
            throws ApproovException {
        addApproov(host, port, path, headers, tls, getServiceMutator());
    }

    /**
     * Adds the Approov protection to the metadata of a gRPC call, as addApproov(host, port, path, headers, tls)
     * does, with every decision made by the given service mutator. The interceptor passes the mutator that was
     * installed when the call started, so that a mutator change while the call is in flight never applies to
     * its later attempts.
     *
     * @param host the host for which to fetch the Approov token
     * @param port the port of the channel, or -1 if not known
     * @param path the RPC path ("/package.Service/Method")
     * @param headers the metadata to update
     * @param tls true if the transport of the call uses TLS
     * @param mutator the service mutator that decides for the call
     * @throws ApproovException if the call is to be aborted
     */
    static void addApproov(String host, int port, String path, Metadata headers, boolean tls,
            ApproovServiceMutator mutator) throws ApproovException {
        // a call before initialize goes out without any Approov processing, as in okhttp
        if (!isApproovServiceEnabled())
            return;

        // bypass mode sends the call unchanged
        if (!isApproovProtectionEnabled())
            return;

        ApproovServiceMutator.ApproovRequest request = new ApproovServiceMutator.ApproovRequest(host, port, path, headers);
        ApproovRequestMutations changes = new ApproovRequestMutations();

        // an excluded call is sent without any change
        if (!callMutator("handleInterceptorShouldProcessRequest",
                () -> mutator.handleInterceptorShouldProcessRequest(request))) {
            ApproovLog.d(TAG, "Excluded, forwarding unmodified: " + host);
            return;
        }

        // request an Approov token for the host, bound to the value of any token binding header
        Approov.TokenFetchResult approovResults = bindAndFetchToken(tokenFetchURL(host, port, tls), headers);

        // provide information about the obtained token or error (note "approov token -check" can
        // be used to check the validity of the token and if you use token annotations they
        // will appear here to determine why a request is being rejected), only at debug level as
        // the loggable token carries the device ID
        if (ApproovLog.isDebugEnabled())
            ApproovLog.d(TAG, "Token for " + host + ": " + approovResults.getLoggableToken());

        // the token fetch status decides the channel: SUCCESS is a token-protected API, UNPROTECTED_URL a
        // secrets-only API (added with -noApproovToken), UNKNOWN_URL a host not added to Approov and every
        // other status a failure
        Approov.TokenFetchStatus tokenStatus = approovResults.getStatus();
        Approov.TokenFetchResult tokenResults = approovResults;
        boolean tokenProtected = (tokenStatus == Approov.TokenFetchStatus.SUCCESS);
        boolean secretsOnly = (tokenStatus == Approov.TokenFetchStatus.UNPROTECTED_URL);
        boolean failure = !tokenProtected && !secretsOnly && (tokenStatus != Approov.TokenFetchStatus.UNKNOWN_URL);
        if (failure && !isApproovApiHost(host)) {
            // a failure status says nothing about the host, so a host that is not an Approov API domain is
            // treated like UNKNOWN_URL and the call is sent untouched; the hook is still consulted so that
            // an app's own mutator may abort it, while the standard decisions never do
            callMutator("handleInterceptorFetchTokenResult",
                    () -> mutator.handleInterceptorFetchTokenResult(tokenResults, host), true);
            ApproovLog.d(TAG, "Approov token fetch for " + host + ": " + describeStatus(approovResults)
                    + ", not an Approov API domain, proceeding untouched");
            return;
        }
        boolean proceedWithHeaders = callMutator("handleInterceptorFetchTokenResult",
                () -> mutator.handleInterceptorFetchTokenResult(tokenResults, host));
        if (tokenStatus == Approov.TokenFetchStatus.UNKNOWN_URL) {
            // a host not added to Approov has nothing added or substituted, whatever the mutator decided
            return;
        }
        if (!tls || (tokenStatus == Approov.TokenFetchStatus.BAD_URL)) {
            // a call that does not use TLS, or whose URL the SDK reports as BAD_URL, never carries Approov
            // protection, whatever the mutator decided; each placeholder it carries is left and named
            ApproovLog.w(TAG, "Call to " + host + (tls ? " has a URL the SDK cannot use" : " does not use TLS")
                    + ", proceeding with no Approov change: " + describeStatus(approovResults));
            warnPlaceholdersLeft(headers, tls ? "the SDK cannot use the URL of the call" : "the call does not use TLS");
            return;
        }
        if (failure && !proceedWithHeaders) {
            // the mutator decided to send the call untouched on a failure status, so it also carries no
            // secure strings
            ApproovLog.d(TAG, "Approov token fetch for " + host + ": " + describeStatus(approovResults)
                    + ", proceeding with no Approov header");
            return;
        }
        if (failure)
            ApproovLog.d(TAG, "Approov token fetch for " + host + ": " + describeStatus(approovResults)
                    + (getUseApproovStatusIfNoToken() ? ", proceeding with the status in the token header"
                    : ", proceeding with an empty token header"));

        // the token and trace headers go on any call the mutator lets proceed with them, where after a failed
        // fetch the token header holds an empty token or the status, and none go on a secrets-only call
        if (proceedWithHeaders && !secretsOnly) {
            String[] tokenHeader = snapshotTokenHeader();
            if (tokenHeader[0] != null) {
                Metadata.Key<String> key = Metadata.Key.of(tokenHeader[0], Metadata.ASCII_STRING_MARSHALLER);
                headers.removeAll(key);
                headers.put(key, buildTokenHeaderValue(tokenHeader[1], approovResults));
                changes.setTokenHeaderKey(tokenHeader[0]);
            }

            // the trace ID header is only sent when the SDK gives a trace ID that is not empty
            String traceIDHeaderKey = getTraceIDHeader();
            String traceID = approovResults.getTraceID();
            if ((traceIDHeaderKey != null) && !traceIDHeaderKey.isEmpty() && (traceID != null) && !traceID.isEmpty()) {
                Metadata.Key<String> key = Metadata.Key.of(traceIDHeaderKey, Metadata.ASCII_STRING_MARSHALLER);
                headers.removeAll(key);
                headers.put(key, traceID);
                changes.setTraceIDHeaderKey(traceIDHeaderKey);
            }
        }

        // deal with any header substitutions, which may require further fetches but these should be using
        // cached results. A secure string is only substituted on a token-protected or secrets-only API. A
        // failed fetch puts its status in place of the placeholder, as evidence for the backend
        List<String> substitutedHeaders = new ArrayList<>();
        Map<Metadata.Key<String>, String> finalSubstitutedHeaderValues = new HashMap<>();
        for (Map.Entry<String, String> entry : getSubstitutionHeaders().entrySet()) {
            String header = entry.getKey();
            String prefix = entry.getValue();
            Metadata.Key<String> key = Metadata.Key.of(header, Metadata.ASCII_STRING_MARSHALLER);
            String value = headers.get(key);
            if ((value != null) && value.startsWith(prefix) && (value.length() > prefix.length())) {
                if (!tokenProtected && !secretsOnly) {
                    ApproovLog.d(TAG, "Secure string not substituted in header " + header + ": token fetch status "
                            + describeStatus(approovResults) + ", placeholder left");
                    continue;
                }
                String secureStringKey = value.substring(prefix.length());
                Approov.TokenFetchResult secureResults;
                try {
                    secureResults = Approov.fetchSecureStringAndWait(secureStringKey, null);
                } catch (RuntimeException e) {
                    ApproovLog.e(TAG, "fetchSecureStringAndWait: " + e);
                    throw new ApproovException(e);
                }
                recordLastARC(secureResults);
                ApproovLog.d(TAG, "Substituting header: " + header + ", " + secureResults.getStatus().toString());
                boolean substitute = callMutator("handleInterceptorHeaderSubstitutionResult",
                        () -> mutator.handleInterceptorHeaderSubstitutionResult(secureResults, header));
                String secureString = secureResults.getSecureString();
                String failureStatus = failureStatusValue(secureResults);
                String substitutedValue = null;
                if (substitute && (secureString != null) && !secureString.isEmpty()) {
                    if (isCarriableHeaderValue(secureString)) {
                        substitutedValue = prefix + secureString;
                        substitutedHeaders.add(header);
                    } else {
                        // the transport would drop the header and log its bytes, or change the value, so the
                        // placeholder stays; the value is never logged
                        ApproovLog.w(TAG, "Secure string not substituted in header " + header
                                + ": the gRPC transport cannot carry a character in the value, placeholder left");
                    }
                } else if (failureStatus != null) {
                    // the failure status replaces the placeholder, after any required prefix
                    ApproovLog.d(TAG, "Secure string not substituted in header " + header
                            + ": secure string fetch status " + describeStatus(secureResults) + ", status sent in its place");
                    substitutedValue = prefix + failureStatus;
                } else {
                    ApproovLog.d(TAG, "Secure string not substituted in header " + header + ": "
                            + (secureResults.getStatus() == Approov.TokenFetchStatus.UNKNOWN_KEY
                            ? "value is not a secure string key" : "no secure string") + ", placeholder left");
                }
                if (substitutedValue != null) {
                    headers.removeAll(key);
                    headers.put(key, substitutedValue);
                    finalSubstitutedHeaderValues.put(key, substitutedValue);
                }
            }
        }
        if (!substitutedHeaders.isEmpty()) {
            changes.setSubstitutionHeaderKeys(substitutedHeaders);
        }

        // call the processed request hook for any final changes (such as message signing). gRPC changes the
        // metadata in place, so the returned request carries the same Metadata instance
        callMutator("handleInterceptorProcessedRequest",
                () -> mutator.handleInterceptorProcessedRequest(request, changes));

        // keep each substituted header single valued after all mutation hooks
        for (Map.Entry<Metadata.Key<String>, String> entry : finalSubstitutedHeaderValues.entrySet()) {
            Metadata.Key<String> key = entry.getKey();
            headers.removeAll(key);
            headers.put(key, entry.getValue());
        }
    }

    /**
     * Logs a warning that names each substitution header the call carries with a placeholder, which is left
     * unchanged for the given reason. A value is never logged.
     *
     * @param headers is the metadata of the call
     * @param reason is why no secure string is substituted
     */
    private static void warnPlaceholdersLeft(Metadata headers, String reason) {
        for (Map.Entry<String, String> entry : getSubstitutionHeaders().entrySet()) {
            String header = entry.getKey();
            String prefix = entry.getValue();
            String value = headers.get(Metadata.Key.of(header, Metadata.ASCII_STRING_MARSHALLER));
            if ((value != null) && value.startsWith(prefix) && (value.length() > prefix.length()))
                ApproovLog.w(TAG, "Secure string not substituted in header " + header + ": " + reason
                        + ", placeholder left");
        }
    }

    /**
     * Determines if the grpc-okhttp transport carries a metadata value unchanged. It sends a value only if every
     * character is printable ASCII, 0x20 to 0x7E: it drops a value with any other character (a tab included) and
     * logs its bytes, and the ASCII marshaller turns a character above 0x7F into '?'.
     *
     * @param value is the metadata value
     * @return true if the transport carries the value unchanged, false otherwise
     */
    static boolean isCarriableHeaderValue(String value) {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c < 0x20) || (c > 0x7e))
                return false;
        }
        return true;
    }

    /**
     * Fetches the token for a call, bound to the value of the token binding header if the call carries it.
     * The SDK holds one binding value for the process, so setting the value and fetching the token are done
     * under a lock, as otherwise two calls binding different values could each get a token bound to the
     * value of the other. Calls without a binding value fetch concurrently.
     *
     * @param url is the URL to fetch the token for
     * @param headers is the metadata that may carry the binding header
     * @return the fetch result, never null
     * @throws ApproovException if the SDK fails or returns no result
     */
    private static Approov.TokenFetchResult bindAndFetchToken(String url, Metadata headers) throws ApproovException {
        String bindingHeader = getBindingHeader();
        String bindingValue = (bindingHeader != null)
                ? headers.get(Metadata.Key.of(bindingHeader, Metadata.ASCII_STRING_MARSHALLER)) : null;
        Approov.TokenFetchResult approovResults;
        try {
            if (bindingValue == null) {
                approovResults = Approov.fetchApproovTokenAndWait(url);
            } else {
                synchronized (BINDING_LOCK) {
                    Approov.setDataHashInToken(bindingValue);
                    approovResults = Approov.fetchApproovTokenAndWait(url);
                }
            }
        } catch (RuntimeException e) {
            ApproovLog.e(TAG, "fetchApproovTokenAndWait: " + e);
            throw new ApproovException(e);
        }
        if (approovResults == null) {
            ApproovLog.e(TAG, "fetchApproovTokenAndWait: no result");
            throw new ApproovException("fetchApproovTokenAndWait: no result");
        }
        recordLastARC(approovResults);
        return approovResults;
    }

    /**
     * Builds the value of the Approov token header from a token fetch result, accounting for the option to
     * use the fetch status as the value when no token is available.
     *
     * @param prefix is the prefix to be placed before the token
     * @param approovResults is the token fetch result
     * @return the value to set on the Approov token header
     */
    static String buildTokenHeaderValue(String prefix, Approov.TokenFetchResult approovResults) {
        String token = approovResults.getToken();
        if (((token == null) || token.isEmpty()) && getUseApproovStatusIfNoToken())
            return prefix + approovResults.getStatus().name();
        return prefix + ((token == null) ? "" : token);
    }

    /**
     * Gets the value written in place of a secure string placeholder when the request continues, which is
     * the status name, such as "REJECTED". SUCCESS has none, as it substitutes the secure string.
     * UNKNOWN_KEY has none either: the value is not a secure string key, so it is left as the app wrote it.
     *
     * @param approovResults is the secure string fetch result
     * @return the status to write in place of the placeholder, or null for SUCCESS and UNKNOWN_KEY
     */
    private static String failureStatusValue(Approov.TokenFetchResult approovResults) {
        Approov.TokenFetchStatus status = approovResults.getStatus();
        if ((status == Approov.TokenFetchStatus.SUCCESS) || (status == Approov.TokenFetchStatus.UNKNOWN_KEY))
            return null;
        return status.name();
    }

    /**
     * Describes a fetch result for a log line or an exception message as the status name and any ARC and
     * rejection reasons. It never includes a token, a secure string or a placeholder.
     *
     * @param approovResults is the fetch result
     * @return the description of the fetch result
     */
    static String describeStatus(Approov.TokenFetchResult approovResults) {
        StringBuilder sb = new StringBuilder(approovResults.getStatus().name());
        String arc = approovResults.getARC();
        if ((arc != null) && !arc.isEmpty())
            sb.append(", ARC ").append(arc);
        String reasons = approovResults.getRejectionReasons();
        if ((reasons != null) && !reasons.isEmpty())
            sb.append(", rejection reasons ").append(reasons);
        return sb.toString();
    }

    /**
     * Normalizes a host as the pins are looked up, in lowercase with one trailing dot removed.
     *
     * @param host is the host
     * @return the normalized host
     */
    static String normalizeHost(String host) {
        String lower = host.toLowerCase(Locale.ROOT);
        return lower.endsWith(".") ? lower.substring(0, lower.length() - 1) : lower;
    }

    /**
     * Determines if a host is an Approov API domain, that is a key of the SDK public-key-sha256 pin set
     * other than the "*" managed trust roots key, compared without regard to case and ignoring one
     * trailing dot. An empty pin set, or one the SDK fails to provide, lists no host. This only decides
     * what happens to a call whose token fetch failed, as one to a host that is not listed is sent
     * untouched unless the app's own mutator aborts it.
     *
     * @param host is the call host
     * @return true if the host is a key of the pin set, false otherwise
     */
    static boolean isApproovApiHost(String host) {
        if (host == null)
            return false;
        Map<String, List<String>> pins;
        try {
            pins = Approov.getPins("public-key-sha256");
        } catch (RuntimeException e) {
            // a pin set that cannot be read lists no host
            ApproovLog.e(TAG, "Approov SDK getPins failed: " + e);
            return false;
        }
        if (pins == null)
            return false;
        String wanted = normalizeHost(host);
        for (String domain : pins.keySet()) {
            if ((domain != null) && !domain.equals("*") && normalizeHost(domain).equals(wanted))
                return true;
        }
        return false;
    }

    // a call into a hook of the service mutator
    interface MutatorHook<T> {
        T call() throws ApproovException;
    }

    // the exceptions created by the standard decisions during the current mutator call on this thread
    private static final ThreadLocal<Set<Throwable>> standardDecisions = new ThreadLocal<>();

    /**
     * Marks an exception as made by a standard decision, so that callMutator passes it through unchanged
     * and may ignore it where the standard decisions never abort a call.
     *
     * @param e is the exception made by the standard decision
     * @return the same exception
     */
    static <E extends ApproovException> E standardDecision(E e) {
        Set<Throwable> made = standardDecisions.get();
        if (made != null)
            made.add(e);
        return e;
    }

    /**
     * Calls a hook of the installed service mutator on the call path as callMutator(hook, call, false).
     *
     * @param hook is the name of the hook, for the log and the exception message
     * @param call is the call into the mutator
     * @return the result of the hook
     * @throws ApproovException if the hook throws one, or throws a RuntimeException
     */
    static <T> T callMutator(String hook, MutatorHook<T> call) throws ApproovException {
        return callMutator(hook, call, false);
    }

    /**
     * Calls a hook of the installed service mutator on the call path. An ApproovException is passed
     * through, except that one raised by a standard decision may be ignored, in which case null is
     * returned. A RuntimeException is logged naming the hook and converted to an ApproovException with the
     * original as its cause, so that the call fails rather than the app.
     *
     * @param hook is the name of the hook
     * @param call is the call into the mutator
     * @param ignoreStandard is true if an exception raised by a standard decision is to be ignored
     * @return the result of the hook, or null if an exception raised by a standard decision was ignored
     * @throws ApproovException if the hook throws one, or throws a RuntimeException
     */
    static <T> T callMutator(String hook, MutatorHook<T> call, boolean ignoreStandard) throws ApproovException {
        Set<Throwable> previous = standardDecisions.get();
        Set<Throwable> made = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        standardDecisions.set(made);
        try {
            return call.call();
        } catch (ApproovException e) {
            if (ignoreStandard && made.contains(e))
                return null;
            throw e;
        } catch (RuntimeException e) {
            ApproovLog.e(TAG, hook + " failed: " + e);
            throw new ApproovException(hook + ": " + e, e);
        } finally {
            if (previous == null)
                standardDecisions.remove();
            else
                standardDecisions.set(previous);
        }
    }

    /**
     * Gets the SDK public-key-sha256 pin set, which maps each Approov API domain, as the SDK spells it, to its
     * base64 pins and the "*" key to the managed trust roots. The pinning HostnameVerifier reads it at each
     * TLS handshake and looks up the pins of a host with normalizeHost on both sides.
     *
     * @return the pin set
     * @throws IllegalStateException if the SDK gives no pin set
     * @throws RuntimeException if the SDK fails to give the pin set
     */
    static Map<String, List<String>> getPinSet() {
        @SuppressWarnings("unchecked")
        Map<String, List<String>> allPins = Approov.getPins("public-key-sha256");
        if (allPins == null)
            throw new IllegalStateException("getPins returned no pins");
        return allPins;
    }

    /**
     * Gets the Attestation Response Code (ARC) from the most recent token, secure string or custom JWT
     * fetch made by this layer, either by the interceptor or by a direct method. It performs no fetch of its
     * own, so it can be read after a rejected request to correlate with your backend API. An empty string
     * is returned if no fetch has been made, if the last fetch carried no ARC, or if ARC is not enabled for
     * the account.
     *
     * @return the ARC of the most recent fetch, or an empty string
     */
    public static synchronized String getLastARC() {
        return lastARC;
    }

    /**
     * Sets an install attributes token to be sent to the server and associated with this particular app
     * installation for future Approov token fetches. The token must be signed, within its expiry time and
     * bound to the correct device ID for it to be accepted by the server. Calling this method ensures that
     * the next call to fetch an Approov token will not use a cached version, so that this information can
     * be transmitted to the server.
     *
     * @param attrs is the signed JWT holding the new install attributes
     * @throws ApproovException if the attrs parameter is invalid, or if Approov protection is not enabled
     */
    public static void setInstallAttributes(String attrs) throws ApproovException {
        requireProtection("setInstallAttributes");
        try {
            Approov.setInstallAttrsInToken(attrs);
            ApproovLog.d(TAG, "setInstallAttributes");
        } catch (RuntimeException e) {
            ApproovLog.e(TAG, "setInstallAttrsInToken: " + e);
            throw new ApproovException(e);
        }
    }

    /**
     * Sets an install attributes token to be sent to the server and associated with this particular
     * app installation for future Approov token fetches. The token must be signed, within its
     * expiry time and bound to the correct device ID for it to be accepted by the server.
     * Calling this method ensures that the next call to fetch an Approov
     * token will not use a cached version, so that this information can be transmitted to the server.
     *
     * @param attrs is the signed JWT holding the new install attributes
     * @return void
     * @throws ApproovException if the attrs parameter is invalid or the SDK is not initialized
     */
    public static void setInstallAttrsInToken(String attrs) throws ApproovException {
        if (!isApproovEnabled()) {
            throw new ApproovException("setInstallAttrsInToken: SDK not initialized");
        }
        try {
            Approov.setInstallAttrsInToken(attrs);
            ApproovLog.d(TAG, "setInstallAttrsInToken");
        } catch (IllegalArgumentException e) {
            ApproovLog.e(TAG, "setInstallAttrsInToken failed with IllegalArgument: " + e.getMessage());
            throw new ApproovException("setInstallAttrsInToken: " + e.getMessage());
        } catch (IllegalStateException e) {
            ApproovLog.e(TAG, "setInstallAttrsInToken failed with IllegalState: " + e.getMessage());
            throw new ApproovException("setInstallAttrsInToken: " + e.getMessage());
        }
    }

}
