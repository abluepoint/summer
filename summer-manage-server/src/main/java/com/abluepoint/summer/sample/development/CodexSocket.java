package com.abluepoint.summer.sample.development;

import static com.abluepoint.summer.sample.development.AgentRuntime.ControlReceipt.ACCEPTED;
import static com.abluepoint.summer.sample.development.AgentRuntime.ControlReceipt.DELIVERY_UNKNOWN;
import static com.abluepoint.summer.sample.development.AgentRuntime.FailureCode.CONNECTION_LOST;
import static com.abluepoint.summer.sample.development.AgentRuntime.FailureCode.PROTOCOL_ERROR;

import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelOption;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioDomainSocketChannel;
import io.netty.handler.codec.http.HttpClientCodec;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame;
import io.netty.handler.codec.http.websocketx.WebSocketClientProtocolConfig;
import io.netty.handler.codec.http.websocketx.WebSocketClientProtocolHandler;
import io.netty.handler.codec.http.websocketx.WebSocketFrameAggregator;
import io.netty.util.concurrent.DefaultThreadFactory;
import java.io.IOException;
import java.net.URI;
import java.net.UnixDomainSocketAddress;
import java.nio.file.Path;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Consumer;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** A WebSocket connection to the local Codex daemon. Closing it only disconnects this client. */
final class CodexSocket implements CodexConnection {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int MAX_FRAME = GeneratedImage.MAX_FRAME;
    private static final int CONNECT_TIMEOUT_MS = 3_000;
    private static final MultiThreadIoEventLoopGroup IO = new MultiThreadIoEventLoopGroup(
            1, new DefaultThreadFactory("codex-local-socket", true), NioIoHandler.newFactory());

    private final Channel channel;
    private final Thread reader;
    private final Semaphore writeSlots = new Semaphore(32);

    CodexSocket(Path codexHome, Consumer<JsonNode> receive, Consumer<AgentRuntime.FailureCode> fault)
            throws IOException, InterruptedException {
        var socket = codexHome.resolve("app-server-control/app-server-control.sock");
        var ready = new CompletableFuture<Void>();
        var frames = new ArrayBlockingQueue<Object>(256);
        var connect = new Bootstrap().group(IO).channel(NioDomainSocketChannel.class)
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, CONNECT_TIMEOUT_MS)
                .handler(new ChannelInitializer<Channel>() {
                    @Override
                    protected void initChannel(Channel client) {
                        var websocket = WebSocketClientProtocolConfig.newBuilder()
                                .webSocketUri(URI.create("ws://localhost/rpc"))
                                .maxFramePayloadLength(MAX_FRAME)
                                .handshakeTimeoutMillis(CONNECT_TIMEOUT_MS)
                                .build();
                        client.pipeline().addLast(new HttpClientCodec(), new HttpObjectAggregator(8192),
                                new WebSocketClientProtocolHandler(websocket), new WebSocketFrameAggregator(MAX_FRAME),
                                new SimpleChannelInboundHandler<TextWebSocketFrame>() {
                                    @Override
                                    public void userEventTriggered(ChannelHandlerContext context, Object event) {
                                        if (event == WebSocketClientProtocolHandler.ClientHandshakeStateEvent.HANDSHAKE_COMPLETE)
                                            ready.complete(null);
                                        context.fireUserEventTriggered(event);
                                    }

                                    @Override
                                    protected void channelRead0(ChannelHandlerContext context, TextWebSocketFrame frame) {
                                        if (!frames.offer(frame.text())) end(context, PROTOCOL_ERROR);
                                    }

                                    @Override
                                    public void channelInactive(ChannelHandlerContext context) {
                                        end(context, CONNECTION_LOST);
                                    }

                                    @Override
                                    public void exceptionCaught(ChannelHandlerContext context, Throwable problem) {
                                        end(context, PROTOCOL_ERROR);
                                    }

                                    private void end(ChannelHandlerContext context, AgentRuntime.FailureCode code) {
                                        ready.completeExceptionally(new IOException("Codex socket connection closed"));
                                        if (!frames.offer(code)) {
                                            frames.clear();
                                            frames.offer(code);
                                        }
                                        context.close();
                                    }
                                });
                    }
                }).connect(UnixDomainSocketAddress.of(socket));
        channel = connect.channel();
        connect.addListener(result -> {
            if (!result.isSuccess()) ready.completeExceptionally(result.cause());
        });
        try {
            ready.get(CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        } catch (ExecutionException | TimeoutException e) {
            channel.close();
            throw new IOException("Cannot connect to the shared Codex App Server", e);
        } catch (InterruptedException interrupted) {
            channel.close();
            throw interrupted;
        }
        reader = Thread.startVirtualThread(() -> {
            try {
                while (true) {
                    Object frame = frames.take();
                    if (frame instanceof AgentRuntime.FailureCode code) {
                        fault.accept(code);
                        return;
                    }
                    JsonNode message = JSON.readTree((String) frame);
                    if (message == null || !message.isObject()) {
                        fault.accept(PROTOCOL_ERROR);
                        return;
                    }
                    if (!message.has("method") && message.path("id").asInt(0) == 1 && message.has("result")
                            && !codexHome.toString().equals(message.path("result").path("codexHome").asString())) {
                        fault.accept(PROTOCOL_ERROR);
                        return;
                    }
                    receive.accept(message);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            } catch (JacksonException invalidFrame) {
                fault.accept(PROTOCOL_ERROR);
            } finally {
                channel.close();
            }
        });
    }

    @Override
    public boolean send(Object frame, CompletableFuture<AgentRuntime.ControlReceipt> receipt) {
        if (!channel.isActive()) return false;
        var message = JSON.writeValueAsString(frame);
        if (!writeSlots.tryAcquire()) return false;
        channel.writeAndFlush(new TextWebSocketFrame(message)).addListener(sent -> {
            writeSlots.release();
            if (receipt != null) receipt.complete(sent.isSuccess() ? ACCEPTED : DELIVERY_UNKNOWN);
            if (!sent.isSuccess()) channel.close();
        });
        return true;
    }

    @Override
    public void close() {
        channel.close();
        reader.interrupt();
    }
}
