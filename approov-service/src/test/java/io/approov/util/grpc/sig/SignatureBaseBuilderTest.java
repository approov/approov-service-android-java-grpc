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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

import io.grpc.Metadata;

/**
 * The signature base of a gRPC call, built from the derived components and the metadata fields.
 */
public class SignatureBaseBuilderTest {
    private static final String PATH = "/package.Service/Method";

    private static Metadata headers() {
        Metadata headers = new Metadata();
        headers.put(Metadata.Key.of("My-Header", Metadata.ASCII_STRING_MARSHALLER), "my \tValuE");
        headers.put(Metadata.Key.of("My-Other-Header", Metadata.ASCII_STRING_MARSHALLER), "my other\tValuE");
        return headers;
    }

    private static String base(SignatureParameters params, Metadata headers) {
        return new SignatureBaseBuilder(params, new TestComponentProvider("example.com:1234", PATH, headers))
                .createSignatureBase();
    }

    private static String lines(String... lines) {
        return String.join("\n", lines);
    }

    @Test
    public void minimal() {
        assertEquals(lines("\"@signature-params\": ();created=123;keyid=\"my-key\";alg=\"my-alg\""),
                base(new SignatureParameters().setCreated(123L).setKeyid("my-key").setAlg("my-alg"), headers()));
    }

    @Test
    public void pathAndAuthority() {
        assertEquals(lines(
                "\"@path\": /package.Service/Method",
                "\"@authority\": example.com:1234",
                "\"@signature-params\": (\"@path\" \"@authority\");created=123;keyid=\"my-key\""),
                base(new SignatureParameters().setCreated(123L).setKeyid("my-key")
                        .addComponentIdentifier(ComponentProvider.DC_PATH)
                        .addComponentIdentifier(ComponentProvider.DC_AUTHORITY), headers()));
    }

    @Test
    public void methodAndTargetUri() {
        assertEquals(lines(
                "\"@method\": POST",
                "\"@target-uri\": https://example.com:1234/package.Service/Method",
                "\"@signature-params\": (\"@method\" \"@target-uri\");created=123"),
                base(new SignatureParameters().setCreated(123L)
                        .addComponentIdentifier(ComponentProvider.DC_METHOD)
                        .addComponentIdentifier(ComponentProvider.DC_TARGET_URI), headers()));
    }

    @Test
    public void fieldsAreTrimmedWithInnerWhitespaceKept() {
        assertEquals(lines(
                "\"my-header\": my \tValuE",
                "\"@signature-params\": (\"my-header\")"),
                base(new SignatureParameters().addComponentIdentifier("My-Header"), headers()));
    }

    @Test
    public void anEmptyFieldIsCoveredWithAnEmptyValue() {
        // a token header sent empty after a failed fetch is still covered
        Metadata headers = headers();
        headers.put(Metadata.Key.of("approov-token", Metadata.ASCII_STRING_MARSHALLER), "");
        assertEquals(lines(
                "\"approov-token\": ",
                "\"@signature-params\": (\"approov-token\")"),
                base(new SignatureParameters().addComponentIdentifier("Approov-Token"), headers));
    }

    @Test
    public void repeatedFieldValuesAreCombined() {
        Metadata headers = headers();
        Metadata.Key<String> key = Metadata.Key.of("x-repeat", Metadata.ASCII_STRING_MARSHALLER);
        headers.put(key, "a");
        headers.put(key, " b ");
        assertEquals(lines(
                "\"x-repeat\": a, b",
                "\"@signature-params\": (\"x-repeat\")"),
                base(new SignatureParameters().addComponentIdentifier("x-repeat"), headers));
    }

    @Test
    public void anAbsentFieldFailsTheBase() {
        try {
            base(new SignatureParameters().addComponentIdentifier("absent"), headers());
            fail("an absent field must not be covered");
        } catch (RuntimeException e) {
            // expected
        }
    }
}
