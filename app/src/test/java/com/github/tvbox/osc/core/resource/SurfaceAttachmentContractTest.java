package com.github.tvbox.osc.core.resource;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

public class SurfaceAttachmentContractTest {
    @Test public void destroyedDetachesOnceAndStaleDestroyCannotDetachNewPlayer() {
        SurfaceAttachment attachment = new SurfaceAttachment();
        Object a = new Object();
        Object b = new Object();
        Object holder = new Object();
        assertNull(attachment.attach(a));
        assertTrue(attachment.attachDisplay(a, holder));
        assertSame(a, attachment.destroyed(holder));
        assertNull(attachment.destroyed(holder));
        assertNull(attachment.displayPlayer());

        attachment.attach(a);
        attachment.attachDisplay(a, holder);
        assertSame(a, attachment.attach(b));
        assertNull(attachment.destroyed(holder));
        assertSame(b, attachment.player());
        assertFalse(attachment.attachDisplay(a, holder));
        assertTrue(attachment.attachDisplay(b, holder));
        assertSame(b, attachment.release());
        assertNull(attachment.release());
    }
}
