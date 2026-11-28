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

import java.util.ArrayList;
import java.util.List;

import io.grpc.Metadata;

// TestComponentProvider gives fixed derived components and reads the fields from gRPC metadata, so that the
// signature base can be checked without a channel
public class TestComponentProvider implements ComponentProvider {
    // the authority, such as "example.com:1234"
    private final String authority;

    // the path, such as "/package.Service/Method"
    private final String path;

    // the metadata the fields are read from
    private final Metadata headers;

    /**
     * Constructs a provider for a POST over https.
     *
     * @param authority is the authority of the request
     * @param path is the path of the request
     * @param headers is the metadata of the request
     */
    TestComponentProvider(String authority, String path, Metadata headers) {
        this.authority = authority;
        this.path = path;
        this.headers = headers;
    }

    @Override
    public String getMethod() {
        return "POST";
    }

    @Override
    public String getAuthority() {
        return authority;
    }

    @Override
    public String getScheme() {
        return "https";
    }

    @Override
    public String getTargetUri() {
        return "https://" + authority + path;
    }

    @Override
    public String getRequestTarget() {
        return path;
    }

    @Override
    public String getPath() {
        return path;
    }

    @Override
    public String getQuery() {
        return "?";
    }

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
        return headers.containsKey(Metadata.Key.of(name, Metadata.ASCII_STRING_MARSHALLER));
    }

    @Override
    public String getField(String name) {
        Iterable<String> values = headers.getAll(Metadata.Key.of(name, Metadata.ASCII_STRING_MARSHALLER));
        if (values == null)
            return null;
        List<String> list = new ArrayList<>();
        for (String value : values)
            list.add(value);
        return ComponentProvider.combineFieldValues(list);
    }

    @Override
    public boolean hasBody() {
        return false;
    }
}
