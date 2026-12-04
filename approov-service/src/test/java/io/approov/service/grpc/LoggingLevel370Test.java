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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.util.Log;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLog;

import java.util.ArrayList;
import java.util.List;

import io.grpc.Metadata;

/**
 * ApproovService.setLoggingLevel, as in the other Approov packages: ERROR writes errors, WARNING
 * adds warnings, INFO (the default) adds information and DEBUG adds the debug lines, among them
 * the loggable token of each call. OFF writes nothing from the layer, errors included. The level
 * is configuration, so initialize never resets it. Debug logging enabled for the ApproovService
 * tag (adb shell setprop log.tag.ApproovService DEBUG, which ShadowLog.setLoggable stands in for)
 * raises any level but OFF to DEBUG, so that the debug lines of a release build can be read
 * without a rebuild.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class LoggingLevel370Test extends RequestPathTestBase {
    private static final String TAG = "ApproovService";

    // a distinctive line logged at each level, and the call that logs it
    private static final String ERROR_LINE = "setInstallAttributes: SDK not initialized";
    private static final String WARNING_LINE = "setTokenHeader: null header";
    private static final String INFO_LINE = "initialize: bypass mode";
    private static final String DEBUG_LINE = "setTokenHeader Probe-Token";

    @Before
    public void clearTheLog() {
        ShadowLog.reset();
    }

    private static List<ShadowLog.LogItem> layerLogs() {
        List<ShadowLog.LogItem> items = new ArrayList<>();
        for (ShadowLog.LogItem item : ShadowLog.getLogs()) {
            if (TAG.equals(item.tag))
                items.add(item);
        }
        return items;
    }

    private static boolean logged(int type, String text) {
        for (ShadowLog.LogItem item : layerLogs()) {
            if ((item.type == type) && (item.msg != null) && item.msg.contains(text))
                return true;
        }
        return false;
    }

    // logs one line at each level: an error (a method that needs protection before initialize), a
    // warning (a null token header), a debug line, then an information line (bypass mode initialize)
    private void logOneLineAtEachLevel() {
        assertThrows(ApproovException.class, () -> ApproovService.setInstallAttributes("attrs"));
        ApproovService.setTokenHeader(null, null);
        ApproovService.setTokenHeader("Probe-Token", "");
        ApproovService.initialize(context, "");
    }

    private void assertLevelsLogged(String what, boolean error, boolean warning, boolean info, boolean debug) {
        assertEquals(what + ": error", error, logged(Log.ERROR, ERROR_LINE));
        assertEquals(what + ": warning", warning, logged(Log.WARN, WARNING_LINE));
        assertEquals(what + ": info", info, logged(Log.INFO, INFO_LINE));
        assertEquals(what + ": debug", debug, logged(Log.DEBUG, DEBUG_LINE));
    }

    // the loggable token lines of a call, with debug logging enabled for the tag if asked
    private List<String> tokenLinesForACall(boolean debugTag) throws Exception {
        startProtected();
        ShadowLog.reset();
        if (debugTag)
            ShadowLog.setLoggable(TAG, Log.DEBUG);
        call(HOST);
        List<String> lines = new ArrayList<>();
        for (ShadowLog.LogItem item : layerLogs()) {
            if (item.msg.startsWith("Token for "))
                lines.add(item.msg);
        }
        return lines;
    }

    @Test
    public void eachLevelLogsItsOwnLinesAndThoseOfTheLevelsBefore() {
        for (ApproovLogLevel level : ApproovLogLevel.values()) {
            ApproovService.resetForTesting();
            ShadowLog.reset();
            ApproovService.setLoggingLevel(level);
            logOneLineAtEachLevel();
            int n = level.ordinal();
            assertLevelsLogged(level.name(), n >= 1, n >= 2, n >= 3, n >= 4);
        }
    }

    @Test
    public void theDefaultIsInfo() {
        logOneLineAtEachLevel();
        assertLevelsLogged("default", true, true, true, false);
    }

    @Test
    public void offLogsNothingFromTheLayer() {
        ApproovService.setLoggingLevel(ApproovLogLevel.OFF);
        logOneLineAtEachLevel();
        assertEquals("layer lines at OFF: " + layerLogs(), 0, layerLogs().size());
    }

    @Test
    public void setLoggingLevelSetsTheLevel() {
        for (ApproovLogLevel level : ApproovLogLevel.values()) {
            ApproovService.setLoggingLevel(level);
            assertSame(level, ApproovLog.getLevel());
        }
    }

    @Test
    public void theDefaultDoesNotLogTheLoggableToken() throws Exception {
        assertEquals(new ArrayList<String>(), tokenLinesForACall(false));
    }

    @Test
    public void debugLogsTheLoggableTokenOfACall() throws Exception {
        ApproovService.setLoggingLevel(ApproovLogLevel.DEBUG);
        List<String> lines = tokenLinesForACall(false);
        assertEquals("one token line: " + lines, 1, lines.size());
        assertTrue(lines.get(0), lines.get(0).startsWith("Token for " + HOST + ": "));
    }

    @Test
    public void debugLoggingForTheTagEnablesDebugLinesAtAnyLevelButOff() throws Exception {
        for (ApproovLogLevel level : ApproovLogLevel.values()) {
            ApproovService.resetForTesting();
            ShadowLog.reset();
            ShadowLog.setLoggable(TAG, Log.DEBUG);
            ApproovService.setLoggingLevel(level);
            logOneLineAtEachLevel();
            boolean on = level != ApproovLogLevel.OFF;
            assertLevelsLogged(level.name() + " with the tag at debug", on, on, on, on);
        }
        // and the loggable token, at the default level
        ApproovService.resetForTesting();
        assertEquals(1, tokenLinesForACall(true).size());
    }

    @Test
    public void debugLoggingForTheTagDoesNotOverrideOff() throws Exception {
        ApproovService.setLoggingLevel(ApproovLogLevel.OFF);
        assertEquals(new ArrayList<String>(), tokenLinesForACall(true));
        assertEquals("layer lines at OFF", 0, layerLogs().size());
    }

    @Test
    public void aLevelSetBeforeTheFirstInitSurvivesIt() {
        // OFF before initialize: initialize logs nothing, and the lines after it neither
        ApproovService.setLoggingLevel(ApproovLogLevel.OFF);
        ApproovService.initialize(context, CONFIG);
        ApproovService.setTokenHeader("Probe-Token", "");
        assertEquals("layer lines at OFF across initialize", 0, layerLogs().size());

        // DEBUG before initialize: debug lines are still logged after it
        ApproovService.resetForTesting();
        ShadowLog.reset();
        ApproovService.setLoggingLevel(ApproovLogLevel.DEBUG);
        ApproovService.initialize(context, CONFIG);
        ApproovService.setTokenHeader("Probe-Token", "");
        assertTrue("debug after initialize", logged(Log.DEBUG, DEBUG_LINE));
        assertSame(ApproovLogLevel.DEBUG, ApproovLog.getLevel());
    }

    @Test
    public void aNullLevelIsRejectedAndLeavesTheLevelUnchanged() {
        ApproovService.setLoggingLevel(ApproovLogLevel.ERROR);
        assertThrows(IllegalArgumentException.class, () -> ApproovService.setLoggingLevel(null));
        assertSame(ApproovLogLevel.ERROR, ApproovLog.getLevel());
        logOneLineAtEachLevel();
        assertLevelsLogged("ERROR kept", true, false, false, false);
    }

    @Test
    public void theLoggedLinesNeverCarryASecureString() throws Exception {
        ApproovService.setLoggingLevel(ApproovLogLevel.DEBUG);
        startProtected("the-key", "the-secret-never-logged");
        ApproovService.addSubstitutionHeader("x-api-key", null);
        Metadata headers = new Metadata();
        headers.put(key("x-api-key"), "the-key");
        ApproovService.addApproov(HOST, PATH, headers);
        for (ShadowLog.LogItem item : layerLogs())
            assertFalse("the secure string is logged: " + item.msg, item.msg.contains("the-secret-never-logged"));
        assertEquals("the secure string was substituted", "the-secret-never-logged", header(headers, "x-api-key"));
    }
}
