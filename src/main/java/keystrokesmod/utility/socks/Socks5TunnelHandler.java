package keystrokesmod.utility.socks;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.util.AttributeKey;
import io.netty.util.ReferenceCountUtil;
import lombok.Getter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.channels.ClosedChannelException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;

public class Socks5TunnelHandler extends ChannelDuplexHandler {
    public static final String NAME = "cypher_socks5_tunnel";
    public static final AttributeKey<Route> ROUTE = AttributeKey.valueOf("cypher_socks5_route");

    private static final int VERSION = 0x05;
    private static final int AUTH_VERSION = 0x01;
    private static final int METHOD_NONE = 0x00;
    private static final int METHOD_USER_PASSWORD = 0x02;
    private static final int METHOD_NO_ACCEPTABLE = 0xFF;
    private static final int COMMAND_CONNECT = 0x01;
    private static final int ADDRESS_IPV4 = 0x01;
    private static final int ADDRESS_DOMAIN = 0x03;
    private static final int ADDRESS_IPV6 = 0x04;

    private static final int STEP_METHOD = 0;
    private static final int STEP_AUTH = 1;
    private static final int STEP_CONNECT = 2;
    private static final int STEP_DONE = 3;

    private static final int MAX_HANDSHAKE_BYTES = 512;
    private static final int MAX_PENDING_WRITES = 128;
    private static final long MAX_PENDING_BYTES = 1L << 20;

    @Getter
    public static class Route {
        private final Socks5Proxy proxy;
        private final InetAddress address;
        private final int port;

        public Route(@NotNull Socks5Proxy proxy, @NotNull InetAddress address, int port) {
            this.proxy = proxy;
            this.address = address;
            this.port = port;
        }
    }

    private static class PendingWrite {
        private final Object message;
        private final ChannelPromise promise;

        private PendingWrite(Object message, ChannelPromise promise) {
            this.message = message;
            this.promise = promise;
        }
    }

    private final Route route;
    private final Deque<PendingWrite> pendingWrites = new ArrayDeque<>();
    private @Nullable ByteBuf handshake;
    private long pendingBytes;
    private boolean flushRequested;
    private boolean greetingSent;
    private int step = STEP_METHOD;

    public Socks5TunnelHandler(@NotNull Route route) {
        this.route = route;
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        if (ctx.channel().isActive()) {
            sendGreeting(ctx);
        }
    }

    @Override
    public void channelActive(ChannelHandlerContext ctx) throws Exception {
        if (!this.greetingSent) {
            sendGreeting(ctx);
        }

        ctx.fireChannelActive();
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) {
        if (this.step == STEP_DONE) {
            ctx.fireChannelRead(msg);
            return;
        }

        if (!(msg instanceof ByteBuf)) {
            fail(ctx, new IOException("SOCKS5: unexpected handshake payload"));
            return;
        }

        ByteBuf data = (ByteBuf) msg;
        try {
            if (this.handshake == null) {
                this.handshake = Unpooled.buffer(64);
            }

            this.handshake.writeBytes(data, data.readerIndex(), data.readableBytes());
        } finally {
            ReferenceCountUtil.release(msg);
        }

        try {
            if (this.handshake.readableBytes() > MAX_HANDSHAKE_BYTES) {
                throw new IOException("SOCKS5: oversized proxy response");
            }

            if (advance(ctx)) {
                complete(ctx);
            }
        } catch (Throwable t) {
            fail(ctx, t);
        }
    }

    @Override
    public void write(ChannelHandlerContext ctx, Object msg, ChannelPromise promise) {
        if (this.step == STEP_DONE || !(msg instanceof ByteBuf)) {
            ctx.write(msg, promise);
            return;
        }

        int size = ((ByteBuf) msg).readableBytes();
        if (this.pendingWrites.size() >= MAX_PENDING_WRITES || this.pendingBytes + size > MAX_PENDING_BYTES) {
            IOException cause = new IOException("SOCKS5: proxy did not complete the handshake in time");
            ReferenceCountUtil.release(msg);
            promise.tryFailure(cause);
            fail(ctx, cause);
            return;
        }

        this.pendingBytes += size;
        this.pendingWrites.add(new PendingWrite(msg, promise));
    }

    @Override
    public void flush(ChannelHandlerContext ctx) {
        if (this.step == STEP_DONE) {
            ctx.flush();
        } else {
            this.flushRequested = true;
        }
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) {
        discard(new ClosedChannelException());
        ctx.fireChannelInactive();
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        fail(ctx, cause);
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) {
        discard(new ClosedChannelException());
    }

    private void sendGreeting(ChannelHandlerContext ctx) {
        this.greetingSent = true;

        ByteBuf greeting = this.route.proxy.hasAuthentication()
                ? Unpooled.wrappedBuffer(new byte[]{VERSION, 0x02, METHOD_NONE, METHOD_USER_PASSWORD})
                : Unpooled.wrappedBuffer(new byte[]{VERSION, 0x01, METHOD_NONE});
        ctx.writeAndFlush(greeting);
    }

    private void sendAuthentication(ChannelHandlerContext ctx) {
        byte[] username = this.route.proxy.getUsername().getBytes(StandardCharsets.UTF_8);
        byte[] password = (this.route.proxy.getPassword() == null ? "" : this.route.proxy.getPassword())
                .getBytes(StandardCharsets.UTF_8);

        ByteBuf buffer = Unpooled.buffer();
        buffer.writeByte(AUTH_VERSION);
        buffer.writeByte(username.length);
        buffer.writeBytes(username);
        buffer.writeByte(password.length);
        buffer.writeBytes(password);
        ctx.writeAndFlush(buffer);
    }

    private void sendRequest(ChannelHandlerContext ctx) {
        byte[] raw = this.route.address.getAddress();
        boolean ipv4 = raw.length == 4;

        ByteBuf buffer = Unpooled.buffer();
        buffer.writeByte(VERSION);
        buffer.writeByte(COMMAND_CONNECT);
        buffer.writeByte(0x00);
        buffer.writeByte(ipv4 ? ADDRESS_IPV4 : ADDRESS_IPV6);
        buffer.writeBytes(raw);
        buffer.writeShort(this.route.getPort());
        ctx.writeAndFlush(buffer);
    }

    private boolean advance(ChannelHandlerContext ctx) throws IOException {
        ByteBuf buffer = this.handshake;
        if (buffer == null) {
            throw new IOException("SOCKS5: missing handshake buffer");
        }

        int start = buffer.readerIndex();
        int readable = buffer.readableBytes();

        if (this.step == STEP_METHOD) {
            if (readable < 2) {
                return false;
            }

            if (buffer.getUnsignedByte(start) != VERSION) {
                throw new IOException("SOCKS5: proxy replied with an unsupported version");
            }

            int method = buffer.getUnsignedByte(start + 1);
            buffer.skipBytes(2);

            if (method == METHOD_NONE) {
                this.step = STEP_CONNECT;
                sendRequest(ctx);
            } else if (method == METHOD_USER_PASSWORD && this.route.proxy.hasAuthentication()) {
                this.step = STEP_AUTH;
                sendAuthentication(ctx);
            } else if (method == METHOD_NO_ACCEPTABLE) {
                throw new IOException("SOCKS5: proxy rejected every offered authentication method");
            } else {
                throw new IOException("SOCKS5: proxy requires the unsupported authentication method " + method);
            }

            return false;
        }

        if (this.step == STEP_AUTH) {
            if (readable < 2) {
                return false;
            }

            if (buffer.getUnsignedByte(start) != AUTH_VERSION || buffer.getUnsignedByte(start + 1) != 0x00) {
                throw new IOException("SOCKS5: proxy rejected the credentials");
            }

            buffer.skipBytes(2);
            this.step = STEP_CONNECT;
            sendRequest(ctx);
            return false;
        }

        if (this.step == STEP_CONNECT) {
            if (readable < 4) {
                return false;
            }

            if (buffer.getUnsignedByte(start) != VERSION) {
                throw new IOException("SOCKS5: proxy replied with an unsupported version");
            }

            int reply = buffer.getUnsignedByte(start + 1);
            if (reply != 0x00) {
                throw new IOException("SOCKS5: proxy refused the connection (" + describeReply(reply) + ")");
            }

            int addressType = buffer.getUnsignedByte(start + 3);
            int addressLength;
            switch (addressType) {
                case ADDRESS_IPV4:
                    addressLength = 4;
                    break;
                case ADDRESS_IPV6:
                    addressLength = 16;
                    break;
                case ADDRESS_DOMAIN:
                    if (readable < 5) {
                        return false;
                    }

                    addressLength = 1 + buffer.getUnsignedByte(start + 4);
                    break;
                default:
                    throw new IOException("SOCKS5: proxy replied with an unknown address type");
            }

            int total = 4 + addressLength + 2;
            if (readable < total) {
                return false;
            }

            buffer.skipBytes(total);
            this.step = STEP_DONE;
            return true;
        }

        return true;
    }

    private void complete(ChannelHandlerContext ctx) {
        ByteBuf remaining = null;
        if (this.handshake != null) {
            if (this.handshake.isReadable()) {
                remaining = Unpooled.copiedBuffer(this.handshake);
            }

            this.handshake.release();
            this.handshake = null;
        }

        if (remaining != null) {
            ctx.fireChannelRead(remaining);
        }

        boolean flush = this.flushRequested;
        for (PendingWrite pending : this.pendingWrites) {
            ctx.write(pending.message, pending.promise);
            flush = true;
        }

        this.pendingWrites.clear();
        this.pendingBytes = 0;
        this.flushRequested = false;

        if (flush) {
            ctx.flush();
        }

        ctx.pipeline().remove(this);
    }

    private void fail(ChannelHandlerContext ctx, Throwable cause) {
        this.step = STEP_DONE;
        discard(cause);
        ctx.close();
        ctx.fireExceptionCaught(cause);
    }

    private void discard(Throwable cause) {
        if (this.handshake != null) {
            this.handshake.release();
            this.handshake = null;
        }

        for (PendingWrite pending : this.pendingWrites) {
            ReferenceCountUtil.release(pending.message);
            pending.promise.tryFailure(cause);
        }

        this.pendingWrites.clear();
        this.pendingBytes = 0;
        this.flushRequested = false;
    }

    private static String describeReply(int reply) {
        switch (reply) {
            case 0x01:
                return "general failure";
            case 0x02:
                return "connection not allowed";
            case 0x03:
                return "network unreachable";
            case 0x04:
                return "host unreachable";
            case 0x05:
                return "connection refused";
            case 0x06:
                return "ttl expired";
            case 0x07:
                return "command not supported";
            case 0x08:
                return "address type not supported";
            default:
                return "error " + reply;
        }
    }
}
