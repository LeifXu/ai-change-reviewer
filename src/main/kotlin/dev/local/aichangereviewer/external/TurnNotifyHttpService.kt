package dev.local.aichangereviewer.external

import com.intellij.openapi.diagnostic.logger
import io.netty.buffer.Unpooled
import io.netty.channel.ChannelFutureListener
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.http.DefaultFullHttpResponse
import io.netty.handler.codec.http.FullHttpRequest
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpResponseStatus
import io.netty.handler.codec.http.HttpUtil
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.QueryStringDecoder
import org.jetbrains.ide.HttpRequestHandler
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets

/**
 * Loopback HTTP entry for "an agent turn finished".
 *
 * The platform built-in server already binds to 127.0.0.1. This handler still
 * rejects a non-loopback peer and a wrong token. The path is
 * [TurnEntry.PATH]. Unknown JSON fields are ignored by [TurnEntry].
 */
class TurnNotifyHttpService : HttpRequestHandler() {
    override fun isSupported(request: FullHttpRequest): Boolean {
        if (request.method() != HttpMethod.POST) {
            return false
        }
        val path = request.uri().substringBefore('?')
        return path == TurnEntry.PATH || path == "${TurnEntry.PATH}/"
    }

    override fun process(
        urlDecoder: QueryStringDecoder,
        request: FullHttpRequest,
        context: ChannelHandlerContext,
    ): Boolean {
        val remote = (context.channel().remoteAddress() as? InetSocketAddress)?.address
        val presented = request.headers().get(TurnEntry.TOKEN_HEADER)
        val body = request.content().toString(StandardCharsets.UTF_8)
        val result = TurnEntry.handle(remote, presented, body, TurnEndpointFile.token())
        if (result.payload == null) {
            send(result.status, result.body, request, context)
            return true
        }
        try {
            when (val outcome = TurnCoordinator.accept(result.payload)) {
                is TurnOutcome.Recorded -> send(200, "ok", request, context)
                is TurnOutcome.NoBaseline -> send(200, "no-baseline", request, context)
                TurnOutcome.NoProject -> send(404, "no open project matches cwd", request, context)
            }
        } catch (failure: RuntimeException) {
            log.warn("Turn entry failed", failure)
            send(500, "turn was not applied", request, context)
        }
        return true
    }

    private fun send(status: Int, text: String, request: FullHttpRequest, context: ChannelHandlerContext) {
        val bytes = text.toByteArray(StandardCharsets.UTF_8)
        val response = DefaultFullHttpResponse(
            HttpVersion.HTTP_1_1,
            HttpResponseStatus.valueOf(status),
            Unpooled.wrappedBuffer(bytes),
        )
        response.headers().set(HttpHeaderNames.CONTENT_TYPE, "text/plain; charset=utf-8")
        response.headers().set(HttpHeaderNames.CONTENT_LENGTH, bytes.size)
        val keepAlive = HttpUtil.isKeepAlive(request)
        HttpUtil.setKeepAlive(response, keepAlive)
        val future = context.writeAndFlush(response)
        if (!keepAlive) {
            future.addListener(ChannelFutureListener.CLOSE)
        }
    }

    companion object {
        private val log = logger<TurnNotifyHttpService>()
    }
}
