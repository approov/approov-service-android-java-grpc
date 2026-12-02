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
import static org.junit.Assert.assertTrue;

import android.util.Log;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLog;

import java.nio.charset.StandardCharsets;

import io.grpc.Metadata;

/**
 * A secure string value is substituted into a header only if the grpc-okhttp transport carries it unchanged
 * (spec 1.4). The transport sends a metadata value only if every byte is printable ASCII, 0x20 to 0x7E: it drops
 * a value with any other byte, a tab included, and logs the value's bytes, and the ASCII marshaller turns a
 * character above 0x7F into '?'. So a value with such a character keeps the placeholder, the call proceeds, and
 * the layer logs a warning that names the header and never the value. Each test reads the header as the
 * transport writes it to the wire, not only as the metadata holds it.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class SecureStringCarriage370Test extends RequestPathTestBase {

    private static final String HEADER = "x-api-key";

    // the values as the mini SDK returns them; the scenario JSON escapes are decoded by the mini SDK
    private static final String TAB_KEY = "ph-tab";
    private static final String TAB_SECRET = "tab\tsecret";
    private static final String NON_ASCII_KEY = "ph-non-ascii";
    private static final String NON_ASCII_SECRET = "cafésecret";
    private static final String DEL_KEY = "ph-del";
    private static final String DEL_SECRET = "del\u007fsecret";
    private static final String PRINTABLE_KEY = "ph-printable";
    private static final String PRINTABLE_SECRET = "printable secret ~!";

    @Before
    public void setUp() {
        ShadowLog.reset();
        startProtected(TAB_KEY, "tab\\tsecret", NON_ASCII_KEY, "caf\\u00e9secret", DEL_KEY, "del\\u007fsecret",
                PRINTABLE_KEY, PRINTABLE_SECRET);
    }

    /** What the grpc-okhttp transport writes for this metadata: the value of the header on the wire, or null. */
    private static String onWire(Metadata metadata, String name) throws Exception {
        byte[][] headers = (byte[][]) Class.forName("io.grpc.internal.TransportFrameUtil")
                .getMethod("toHttp2Headers", Metadata.class).invoke(null, metadata);
        for (int i = 0; i + 1 < headers.length; i += 2) {
            if (new String(headers[i], StandardCharsets.US_ASCII).equals(name))
                return new String(headers[i + 1], StandardCharsets.US_ASCII);
        }
        return null;
    }

    private static Metadata process(String value) throws ApproovException {
        Metadata metadata = new Metadata();
        metadata.put(key(HEADER), value);
        ApproovService.addApproov(HOST, 443, PATH, metadata, true);
        return metadata;
    }

    private static boolean warned(String text) {
        for (ShadowLog.LogItem item : ShadowLog.getLogs()) {
            if ((item.type == Log.WARN) && (item.msg != null) && item.msg.contains(text))
                return true;
        }
        return false;
    }

    private static void assertNeverLogged(String secret) {
        for (ShadowLog.LogItem item : ShadowLog.getLogs()) {
            assertFalse("the secure string value was logged: " + item.tag,
                    (item.msg != null) && item.msg.contains(secret));
        }
    }

    private void assertPlaceholderKept(String placeholder, String secret) throws Exception {
        Metadata metadata = process(placeholder);
        assertEquals("metadata keeps the placeholder", placeholder, header(metadata, HEADER));
        assertEquals("the wire carries the placeholder", placeholder, onWire(metadata, HEADER));
        assertTrue("a warning names the header", warned(HEADER));
        assertNeverLogged(secret);
    }

    @Test
    public void aValueWithATabKeepsThePlaceholder() throws Exception {
        assertPlaceholderKept(TAB_KEY, TAB_SECRET);
    }

    @Test
    public void aValueWithACharacterAboveAsciiKeepsThePlaceholder() throws Exception {
        assertPlaceholderKept(NON_ASCII_KEY, NON_ASCII_SECRET);
    }

    @Test
    public void aValueWithDeleteKeepsThePlaceholder() throws Exception {
        assertPlaceholderKept(DEL_KEY, DEL_SECRET);
    }

    @Test
    public void aRequiredPrefixIsKeptWithThePlaceholder() throws Exception {
        ApproovService.addSubstitutionHeader(HEADER, "Bearer ");
        Metadata metadata = process("Bearer " + TAB_KEY);
        assertEquals("Bearer " + TAB_KEY, header(metadata, HEADER));
        assertEquals("Bearer " + TAB_KEY, onWire(metadata, HEADER));
        assertTrue(warned(HEADER));
        assertNeverLogged(TAB_SECRET);
    }

    @Test
    public void control_aPrintableValueIsSubstitutedAndCarried() throws Exception {
        Metadata metadata = process(PRINTABLE_KEY);
        assertEquals(PRINTABLE_SECRET, header(metadata, HEADER));
        assertEquals(PRINTABLE_SECRET, onWire(metadata, HEADER));
        assertFalse("no carriage warning for a printable value", warned("cannot carry"));
    }

    @Override
    void startProtected(String... secureStrings) {
        super.startProtected(secureStrings);
        ApproovService.addSubstitutionHeader(HEADER, null);
    }
}
