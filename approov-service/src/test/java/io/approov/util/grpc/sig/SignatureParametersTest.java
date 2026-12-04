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

package io.approov.util.grpc.sig;

import static org.junit.Assert.*;

import org.junit.Test;
import java.util.Collections;
import io.approov.util.grpc.http.sfv.BooleanItem;
import io.approov.util.grpc.http.sfv.Parameters;
import io.approov.util.grpc.http.sfv.StringItem;

public class SignatureParametersTest {

    @Test
    public void toComponentValue() {
        assertParams("minimal",
                new SignatureParameters()
                        .setCreated(123L)
                        .setKeyid("my-key")
                        .setAlg("my-alg"),
                "();created=123;keyid=\"my-key\";alg=\"my-alg\""
        );
        assertParams("selective",
                new SignatureParameters()
                        .addComponentIdentifier(ComponentProvider.DC_AUTHORITY)
                        .addComponentIdentifier("Content-Type")
                        .setCreated(123L)
                        .setKeyid("my-key"),
                "(\"@authority\" \"content-type\");created=123;keyid=\"my-key\""
        );
        assertParams("full",
                new SignatureParameters()
                        .addComponentIdentifier("Date")
                        .addComponentIdentifier(ComponentProvider.DC_METHOD)
                        .addComponentIdentifier(ComponentProvider.DC_PATH)
                        .addComponentIdentifier(ComponentProvider.DC_QUERY)
                        .addComponentIdentifier(ComponentProvider.DC_AUTHORITY)
                        .addComponentIdentifier("Content-Type")
                        .addComponentIdentifier("Content-Digest")
                        .addComponentIdentifier("Content-Length")
                        .setCreated(123L)
                        .setKeyid("my-key"),
                "(\"date\" \"@method\" \"@path\" \"@query\" \"@authority\" \"content-type\" \"content-digest\" \"content-length\");created=123;keyid=\"my-key\""
        );
    }

    @Test
    public void containsComponentIdentifier() {
        SignatureParameters params = new SignatureParameters();

        // Add a component identifier without parameters
        params.addComponentIdentifier("content-type");

        // Add a component identifier with parameters
        Parameters sfvParams = Parameters.valueOf(
            Collections.singletonMap("req", (Object) BooleanItem.valueOf(true))
        );
        StringItem itemWithParams = StringItem.valueOf("accept").withParams(sfvParams);
        params.addComponentIdentifier(itemWithParams);

        // Test containsComponentIdentifier(String) - ignores parameters
        assertTrue(params.containsComponentIdentifier("content-type"));
        assertTrue(params.containsComponentIdentifier("accept"));
        assertFalse(params.containsComponentIdentifier("not-present"));

        // Test containsComponentIdentifier(StringItem) - includes parameters
        assertTrue(params.containsComponentIdentifier(StringItem.valueOf("content-type")));
        assertTrue(params.containsComponentIdentifier(itemWithParams));

        // A StringItem with same value but different parameters should not match
        assertFalse(params.containsComponentIdentifier(StringItem.valueOf("accept")));
    }

    private void assertParams(String name, SignatureParameters params, String expected) {
        String actual = params.toComponentValue().serialize();
        assertEquals("Params failure - "+name, expected, actual);
    }

    /**
     * A leading empty field value keeps its separator when repeated field values are
     * combined (RFC 9421 section 2.1); separation is by element, not by accumulated
     * length. A single empty value canonicalises to the empty string, an absent field
     * to null.
     */
    @org.junit.Test
    public void testCombineFieldValuesKeepsSeparatorAfterEmptyLeadingValue() {
        org.junit.Assert.assertEquals(", value", ComponentProvider.combineFieldValues(java.util.Arrays.asList("", "value")));
        org.junit.Assert.assertEquals(", ", ComponentProvider.combineFieldValues(java.util.Arrays.asList("", "")));
        org.junit.Assert.assertEquals("", ComponentProvider.combineFieldValues(java.util.Arrays.asList("   ")));
        org.junit.Assert.assertEquals("a, b", ComponentProvider.combineFieldValues(java.util.Arrays.asList(" a ", "b")));
        org.junit.Assert.assertNull(ComponentProvider.combineFieldValues(null));
        org.junit.Assert.assertNull(ComponentProvider.combineFieldValues(java.util.Collections.emptyList()));
    }

    @Test
    public void aComponentIsCoveredOnce() {
        // RFC 9421 section 2: each component identifier occurs only once
        SignatureParameters params = new SignatureParameters()
                .addComponentIdentifier("@method")
                .addComponentIdentifier("Authorization")
                .addComponentIdentifier("authorization")
                .addComponentIdentifier(StringItem.valueOf("authorization"))
                .addComponentIdentifier("@method");
        assertEquals("(\"@method\" \"authorization\")", params.toComponentValue().serialize());
    }

    @Test
    public void theSameFieldWithOtherParametersIsAnotherComponent() {
        SignatureParameters params = new SignatureParameters()
                .addComponentIdentifier("example-dict")
                .addComponentIdentifier(StringItem.valueOf("example-dict")
                        .withParams(Parameters.valueOf(Collections.singletonMap("sf", BooleanItem.valueOf(true)))));
        assertEquals("(\"example-dict\" \"example-dict\";sf)", params.toComponentValue().serialize());
    }

    @Test
    public void aParsedSignatureInputKeepsARepeatAsReceived() {
        io.approov.util.grpc.http.sfv.Dictionary input = io.approov.util.grpc.http.sfv.Parser
                .parseDictionary("sig=(\"authorization\" \"authorization\");created=1");
        SignatureParameters params = SignatureParameters.fromDictionaryEntry(input, "sig");
        assertEquals(2, params.getComponentIdentifiers().size());
    }
}
