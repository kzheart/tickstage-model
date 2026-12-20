package dev.tickstage.model;

import dev.tickstage.model.wire.HostProtocol;
import io.netty.channel.*;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.UUID;
import java.util.function.IntPredicate;
import java.util.logging.Logger;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class HostMaskTest {
    private final UUID player = UUID.randomUUID();
    private final HostMask mask = new HostMask(new HostProtocol() {
        public String encoder() { return "encoder"; }
        public Channel channel(Player p) { throw new AssertionError(); }
        public Object snapshot(LivingEntity h, boolean hide) { throw new AssertionError(); }
        public Object mask(Object msg, IntPredicate hidden) {
            if (msg.equals("bad")) throw new IllegalArgumentException("invalid metadata");
            return hidden.test(501) && msg.equals("gear") ? "empty" : msg;
        }
        public Object afterSpawn(Object msg, IntPredicate hidden) {
            return hidden.test(501) && msg.equals("spawn") ? "flags" : null;
        }
    }, Logger.getAnonymousLogger());

    private EmbeddedChannel channel() {
        var c = new EmbeddedChannel();
        c.pipeline().addLast("encoder", new ChannelOutboundHandlerAdapter());
        return c;
    }

    @Test void spawnOrderReplacementAndIdempotentCleanup() {
        var a = channel();
        var b = channel();
        try {
            var first = mask.connect(player, a);
            assertTrue(first.matches(a));
            assertFalse(first.matches(b));
            first.change(501, true);
            a.runPendingTasks();
            assertTrue(first.matches(a));
            assertFalse(first.matches(b));
            a.writeOutbound("spawn", "gear");
            assertEquals("spawn", a.readOutbound());
            assertEquals("flags", a.readOutbound());
            assertEquals("empty", a.readOutbound());
            first.change(501, false);
            a.runPendingTasks();
            a.writeOutbound("gear");
            assertEquals("gear", a.readOutbound());
            var second = mask.connect(player, b);
            a.runPendingTasks();
            b.runPendingTasks();
            assertNull(a.pipeline().context(first));
            assertTrue(second.matches(b));
            b.pipeline().addAfter("encoder", "unbundler", new ChannelOutboundHandlerAdapter());
            assertFalse(second.matches(b));
            mask.close();
            mask.close();
            b.runPendingTasks();
            assertNull(b.pipeline().context(second));
        } finally { a.finishAndReleaseAll(); b.finishAndReleaseAll(); }
    }

    @Test void malformedPacketPassesThroughAndInvalidatesConnection() {
        var c = channel();
        try {
            var session = mask.connect(player, c);
            session.change(501, true);
            c.runPendingTasks();
            c.writeOutbound("bad", "gear");
            assertEquals("bad", c.readOutbound());
            assertEquals("gear", c.readOutbound());
            assertFalse(session.matches(c));
        } finally { mask.close(); c.finishAndReleaseAll(); }
    }

    @Test void failedWriteSignalsResetWithoutRetryingTheSamePacket() {
        var c = channel();
        try {
            c.pipeline().replace("encoder", "encoder", new ChannelOutboundHandlerAdapter() {
                @Override public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
                    promise.setFailure(new IllegalStateException("encoder rejected packet"));
                }
            });
            var session = mask.connect(player, c);
            session.change(501, true);
            c.runPendingTasks();
            var result = c.writeAndFlush("gear");
            c.runPendingTasks();
            assertInstanceOf(IllegalStateException.class, result.cause());
            assertFalse(session.matches(c));
            assertNull(c.readOutbound());
        } finally { mask.close(); c.finishAndReleaseAll(); }
    }

    @Test void unsupportedVersionsNeverLoadNms() {
        assertThrows(UnsupportedOperationException.class, () -> HostProtocol.resolve("unknown"));
    }
}
