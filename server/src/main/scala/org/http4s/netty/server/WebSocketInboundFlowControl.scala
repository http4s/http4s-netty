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

import io.netty.channel.ChannelDuplexHandler
import io.netty.channel.ChannelHandlerContext
import io.netty.handler.codec.http.websocketx.WebSocketFrame
import org.http4s.netty.void

import java.util

private[server] final class WebSocketInboundFlowControl extends ChannelDuplexHandler {
  private val queue = new util.ArrayDeque[WebSocketFrame]()
  private var demand = false
  private var draining = false

  private def drain(ctx: ChannelHandlerContext, notifyComplete: Boolean): Unit = {
    draining = true
    try
      while (demand && !queue.isEmpty) {
        val frame = queue.poll()
        if (frame.isFinalFragment) demand = false
        ctx.fireChannelRead(frame)
        if (notifyComplete && !demand) void(ctx.fireChannelReadComplete())
      }
    finally
      draining = false
  }

  private def releaseQueue(): Unit = {
    var frame = queue.poll()
    while (frame != null) {
      void(frame.release())
      frame = queue.poll()
    }
  }

  override def channelRead(ctx: ChannelHandlerContext, msg: AnyRef): Unit =
    msg match {
      case frame: WebSocketFrame =>
        void(queue.add(frame))
        if (!draining) drain(ctx, notifyComplete = false)
      case _ =>
        void(ctx.fireChannelRead(msg))
    }

  override def read(ctx: ChannelHandlerContext): Unit = {
    demand = true
    if (!draining) {
      drain(ctx, notifyComplete = true)
      if (demand) void(ctx.read())
    }
  }

  override def channelInactive(ctx: ChannelHandlerContext): Unit = {
    releaseQueue()
    super.channelInactive(ctx)
  }

  override def handlerRemoved(ctx: ChannelHandlerContext): Unit = releaseQueue()
}
