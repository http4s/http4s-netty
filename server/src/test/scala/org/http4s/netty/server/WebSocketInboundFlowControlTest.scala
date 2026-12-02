/*
 * Copyright 2020 http4s.org
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.http4s.netty.server

import io.netty.channel.embedded.EmbeddedChannel
import io.netty.handler.codec.http.DefaultHttpRequest
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpVersion
import io.netty.handler.codec.http.websocketx.ContinuationWebSocketFrame
import io.netty.handler.codec.http.websocketx.PingWebSocketFrame
import io.netty.handler.codec.http.websocketx.TextWebSocketFrame
import io.netty.handler.codec.http.websocketx.WebSocketFrame
import munit.FunSuite
import org.http4s.netty.void

import java.nio.charset.StandardCharsets

class WebSocketInboundFlowControlTest extends FunSuite {

  private def newChannel(): EmbeddedChannel = {
    val channel = new EmbeddedChannel()
    channel.config().setAutoRead(false)
    channel.pipeline().addLast(new WebSocketInboundFlowControl())
    channel
  }

  private def received(channel: EmbeddedChannel): List[String] =
    Iterator
      .continually(channel.readInbound[WebSocketFrame]())
      .takeWhile(_ != null)
      .map { frame =>
        val text = frame.content().toString(StandardCharsets.UTF_8)
        void(frame.release())
        text
      }
      .toList

  test("frames are held until a read asks for them - one msg per read") {
    val channel = newChannel()
    void {
      channel.writeInbound(
        new TextWebSocketFrame("a"),
        new TextWebSocketFrame("b"),
        new TextWebSocketFrame("c"))
    }
    assertEquals(received(channel), Nil)

    channel.read()
    assertEquals(received(channel), List("a"))
    channel.read()
    assertEquals(received(channel), List("b"))
    channel.read()
    assertEquals(received(channel), List("c"))
    void(channel.finishAndReleaseAll())
  }

  test("a read before the frames arrive releases the first message only") {
    val channel = newChannel()
    channel.read()
    void(channel.writeInbound(new TextWebSocketFrame("a"), new TextWebSocketFrame("b")))
    assertEquals(received(channel), List("a"))
    void(channel.finishAndReleaseAll())
  }

  test("the fragments of a message are released together") {
    val channel = newChannel()
    void {
      channel.writeInbound(
        new TextWebSocketFrame(false, 0, "a1"),
        new ContinuationWebSocketFrame(false, 0, "a2"),
        new ContinuationWebSocketFrame(true, 0, "a3"),
        new TextWebSocketFrame("b")
      )
    }
    channel.read()
    assertEquals(received(channel), List("a1", "a2", "a3"))
    channel.read()
    assertEquals(received(channel), List("b"))
    void(channel.finishAndReleaseAll())
  }

  test("an incomplete message keeps the demand for the next socket read") {
    val channel = newChannel()
    void(channel.writeInbound(new TextWebSocketFrame(false, 0, "a1")))
    channel.read()
    assertEquals(received(channel), List("a1"))
    void(
      channel.writeInbound(
        new ContinuationWebSocketFrame(true, 0, "a2"),
        new TextWebSocketFrame("b")
      )
    )
    assertEquals(received(channel), List("a2"))
    void(channel.finishAndReleaseAll())
  }

  test("a control frame between fragments counts as a message") {
    val channel = newChannel()
    void(
      channel.writeInbound(
        new TextWebSocketFrame(false, 0, "a1"),
        new PingWebSocketFrame(),
        new ContinuationWebSocketFrame(true, 0, "a2")
      )
    )
    channel.read()
    assertEquals(received(channel), List("a1", ""))
    channel.read()
    assertEquals(received(channel), List("a2"))
    void(channel.finishAndReleaseAll())
  }

  test("non-WebSocket frames pass through") {
    val channel = newChannel()
    val request = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/")
    void(channel.writeInbound(request))
    assertEquals(channel.readInbound[AnyRef](), request)
    void(channel.finishAndReleaseAll())
  }

  test("channel closure releases held frames") {
    val channel = newChannel()
    val frames = List(new TextWebSocketFrame("a"), new TextWebSocketFrame("b"))
    void(channel.writeInbound(frames *))
    void(channel.close().sync())
    assertEquals(frames.map(_.refCnt()), List(0, 0))
    assertEquals(received(channel), Nil)
  }
}
