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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.criticalblue.approovsdk.Approov;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import io.grpc.Metadata;

/**
 * A call is sent with a token bound to its own binding header value. The SDK keeps one binding
 * value for the process, which the token fetch reads when it builds its request, so two calls that
 * bind different values (an OAuth refresh with calls carrying the old and the new token in flight)
 * must not mix them. The value is set and the token is fetched under one lock for a call that
 * carries a binding value, while calls without one still fetch at the same time.
 *
 * The SDK here is a hook whose fetch waits for both calls to set their value (or 300 ms) and
 * returns a token that names the value current when it completes, as the pay claim of a real token
 * would.
 */
@RunWith(RobolectricTestRunner.class)
@Config(manifest = Config.NONE)
public class TokenBindingAtomicity370Test extends RequestPathTestBase {
    private final AtomicReference<String> currentBinding = new AtomicReference<>();
    private volatile CountDownLatch gate;
    private final AtomicInteger concurrentFetches = new AtomicInteger();
    private final AtomicInteger maxConcurrentFetches = new AtomicInteger();

    @Before
    public void startWithBindingSdk() {
        startProtected();
        sdk = RecordingSdk.install(new RecordingSdk() {
            @Override
            public void setDataHashInToken(String data) {
                calls.add("setDataHashInToken");
                currentBinding.set(data);
                CountDownLatch latch = gate;
                if (latch != null)
                    latch.countDown();
            }

            @Override
            public Approov.TokenFetchResult fetchApproovTokenAndWait(String url) {
                calls.add("fetchApproovTokenAndWait:" + url);
                int now = concurrentFetches.incrementAndGet();
                maxConcurrentFetches.accumulateAndGet(now, Math::max);
                // the value current when the fetch starts is the one a bound request must get
                String boundAtStart = currentBinding.get();
                try {
                    CountDownLatch latch = gate;
                    if (latch != null)
                        latch.await(300, TimeUnit.MILLISECONDS);
                    else
                        Thread.sleep(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    concurrentFetches.decrementAndGet();
                }
                return result(Approov.TokenFetchStatus.SUCCESS, "pay=" + currentBinding.get() + ";start=" + boundAtStart, "");
            }
        });
        ApproovService.setBindingHeader("authorization");
    }

    // sends one call per binding value from its own thread, all at once, and returns the token each
    // call carried, by binding value
    private Map<String, String> sendConcurrently(String... bindings) throws Exception {
        Map<String, String> tokens = new ConcurrentHashMap<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        CountDownLatch start = new CountDownLatch(1);
        Thread[] threads = new Thread[bindings.length];
        for (int i = 0; i < bindings.length; i++) {
            String binding = bindings[i];
            String name = (binding != null) ? binding : "none-" + i;
            threads[i] = new Thread(() -> {
                try {
                    start.await();
                    Metadata headers = new Metadata();
                    if (binding != null)
                        headers.put(key("authorization"), binding);
                    ApproovService.addApproov(HOST, PATH, headers);
                    tokens.put(name, header(headers, "Approov-Token"));
                } catch (Throwable t) {
                    failure.compareAndSet(null, t);
                }
            });
            threads[i].start();
        }
        start.countDown();
        for (Thread thread : threads)
            thread.join(10000);
        assertNull(String.valueOf(failure.get()), failure.get());
        return tokens;
    }

    @Test
    public void eachCallCarriesATokenBoundToItsOwnValue() throws Exception {
        gate = new CountDownLatch(2);
        Map<String, String> tokens = sendConcurrently("Bearer old", "Bearer new");
        assertTrue(tokens.get("Bearer old"), tokens.get("Bearer old").startsWith("pay=Bearer old;"));
        assertTrue(tokens.get("Bearer new"), tokens.get("Bearer new").startsWith("pay=Bearer new;"));
    }

    @Test
    public void theValueIsSetBeforeTheFetchOfTheSameCall() throws Exception {
        gate = null;
        sendConcurrently("Bearer only");
        List<String> calls = sdk.snapshot();
        int set = calls.indexOf("setDataHashInToken");
        int fetch = calls.indexOf("fetchApproovTokenAndWait:https://" + HOST);
        assertTrue(calls.toString(), (set >= 0) && (fetch > set));
    }

    @Test
    public void control_callsWithoutABindingValueNeverSetOne() throws Exception {
        gate = null;
        sendConcurrently((String) null);
        assertEquals(sdk.snapshot().toString(), 0, sdk.count("setDataHashInToken"));
    }

    @Test
    public void control_callsWithoutABindingValueFetchConcurrently() throws Exception {
        // neither call carries the binding header: the fetches are not serialized, so both are
        // inside the SDK at the same time
        CountDownLatch bothInside = new CountDownLatch(2);
        // a fetch sees the other one inside only if its wait ends before the timeout; serialized fetches make
        // the first wait time out, so the count of waits that saw both inside stays below two
        AtomicInteger sawBothInside = new AtomicInteger();
        sdk = RecordingSdk.install(new RecordingSdk() {
            @Override
            public Approov.TokenFetchResult fetchApproovTokenAndWait(String url) {
                bothInside.countDown();
                try {
                    if (bothInside.await(2, TimeUnit.SECONDS))
                        sawBothInside.incrementAndGet();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return result(Approov.TokenFetchStatus.SUCCESS, "unbound", "");
            }
        });
        sendConcurrently(null, null);
        assertEquals("the unbound fetches did not overlap", 2, sawBothInside.get());
    }

    @Test
    public void control_boundCallsAreSerialized() throws Exception {
        gate = null;
        sendConcurrently("Bearer a", "Bearer b", "Bearer c");
        assertTrue("bound fetches overlapped: " + maxConcurrentFetches.get(), maxConcurrentFetches.get() <= 1);
    }
}
