package com.github.tvbox.osc.subtitle;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import okhttp3.Call;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SubtitleLoadHandleTest {
    @Test public void cancelBeforeAttachRejectsNetworkStart() {
        SubtitleLoader.LoadHandle handle = new SubtitleLoader.LoadHandle();
        handle.cancel();
        assertTrue(handle.isCancelled());
        assertFalse(handle.attach(fakeCall(new AtomicInteger(), new AtomicBoolean())));
        handle.cancel();
    }

    @Test public void attachedCallIsCancelledExactlyOnce() {
        AtomicInteger cancels = new AtomicInteger();
        AtomicBoolean cancelled = new AtomicBoolean();
        Call call = fakeCall(cancels, cancelled);
        SubtitleLoader.LoadHandle handle = new SubtitleLoader.LoadHandle();
        assertTrue(handle.attach(call));

        handle.cancel();
        handle.cancel();

        assertEquals(1, cancels.get());
        assertTrue(cancelled.get());
        assertTrue(handle.isCancelled());
    }

    @Test public void completedCallIsNotRetainedForLaterCancellation() {
        AtomicInteger cancels = new AtomicInteger();
        Call call = fakeCall(cancels, new AtomicBoolean());
        SubtitleLoader.LoadHandle handle = new SubtitleLoader.LoadHandle();
        assertTrue(handle.attach(call));
        handle.finished(call);
        handle.cancel();
        assertEquals(0, cancels.get());
    }

    @Test public void staleRenderTaskCannotOverwriteCurrentSession() {
        AtomicReference<UIRenderTask> current = new AtomicReference<>();
        List<String> renders = new ArrayList<>();
        SubtitleEngine.OnSubtitleChangeListener listener = subtitle ->
                renders.add(subtitle == null ? "null" : "subtitle");
        UIRenderTask old = new UIRenderTask(listener, task -> current.get() == task);
        UIRenderTask latest = new UIRenderTask(listener, task -> current.get() == task);
        current.set(latest);

        old.run();
        latest.run();

        assertEquals(1, renders.size());
    }

    private static Call fakeCall(AtomicInteger cancels, AtomicBoolean cancelled) {
        return (Call) Proxy.newProxyInstance(Call.class.getClassLoader(), new Class<?>[]{Call.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "cancel":
                            cancels.incrementAndGet();
                            cancelled.set(true);
                            return null;
                        case "isCanceled":
                            return cancelled.get();
                        case "isExecuted":
                            return false;
                        case "clone":
                            return proxy;
                        case "toString":
                            return "FakeCall";
                        default:
                            throw new UnsupportedOperationException(method.getName());
                    }
                });
    }
}
