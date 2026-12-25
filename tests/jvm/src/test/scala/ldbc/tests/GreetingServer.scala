/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import java.io.{ DataInputStream, InputStream, OutputStream }
import java.net.{ InetAddress, ServerSocket, Socket as JSocket }
import java.nio.charset.StandardCharsets.UTF_8

import cats.effect.{ IO, Resource }

/**
 * Servers that control how the server's first packet, the greeting, reaches the client.
 *
 * Every server listens on the loopback interface and returns the port it listens on.
 */
object GreetingServer:

  /**
   * A relay to the MySQL server at `127.0.0.1:upstreamPort` that sends the server's greeting one byte at a time, so
   * that the client receives its header and its payload over many reads. Everything after the greeting is relayed as
   * it is.
   */
  def fragmenting(upstreamPort: Int): Resource[IO, Int] =
    listen { client =>
      val upstream = new JSocket("127.0.0.1", upstreamPort)
      client.setTcpNoDelay(true)
      daemon { () =>
        val (header, greeting) = readPacket(upstream.getInputStream)
        val out                = client.getOutputStream
        (header ++ greeting).foreach { byte =>
          out.write(byte.toInt)
          out.flush()
          Thread.sleep(2)
        }
        pipe(upstream.getInputStream, out)
        client.close()
      }
      pipe(client.getInputStream, upstream.getOutputStream)
      upstream.close()
    }

  /**
   * A server that answers every connection with an ERR packet in place of the greeting, as MySQL does when it refuses
   * a connection before the handshake (for example error 1040, too many connections). The ERR packet has no SQL state,
   * because the client has not announced `CLIENT_PROTOCOL_41` yet.
   */
  def rejecting(errorCode: Int, message: String): Resource[IO, Int] =
    listen { client =>
      val payload = Array(0xff.toByte, errorCode.toByte, (errorCode >> 8).toByte) ++ message.getBytes(UTF_8)
      client.getOutputStream.write(header(payload.length) ++ payload)
      client.getOutputStream.flush()
      client.getInputStream.read()
      client.close()
    }

  /**
   * A server that sends only the header of a greeting announcing `length` bytes of payload and then sends nothing more,
   * holding the connection open until the client closes it.
   */
  def oversized(length: Int): Resource[IO, Int] =
    listen { client =>
      client.getOutputStream.write(header(length))
      client.getOutputStream.flush()
      client.getInputStream.read()
      client.close()
    }

  private def header(length: Int): Array[Byte] =
    Array(length.toByte, (length >> 8).toByte, (length >> 16).toByte, 0.toByte)

  private def listen(serve: JSocket => Unit): Resource[IO, Int] =
    Resource
      .make(IO.blocking(new ServerSocket(0, 50, InetAddress.getLoopbackAddress)))(s => IO.blocking(s.close()))
      .flatMap { listener =>
        val loop = IO.blocking {
          while !listener.isClosed do
            try
              val client = listener.accept()
              daemon(() => serve(client))
            catch case _: Throwable => ()
        }
        Resource
          .make(loop.start)(fiber => IO.blocking(listener.close()) *> fiber.join.void)
          .map(_ => listener.getLocalPort)
      }

  private def daemon(body: () => Unit): Unit =
    val thread = new Thread(() =>
      try body()
      catch case _: Throwable => ()
    )
    thread.setDaemon(true)
    thread.start()

  private def readPacket(in: InputStream): (Array[Byte], Array[Byte]) =
    val data   = new DataInputStream(in)
    val header = new Array[Byte](4)
    data.readFully(header)
    val length  = (header(0) & 0xff) | ((header(1) & 0xff) << 8) | ((header(2) & 0xff) << 16)
    val payload = new Array[Byte](length)
    data.readFully(payload)
    (header, payload)

  private def pipe(in: InputStream, out: OutputStream): Unit =
    val buffer = new Array[Byte](8192)
    var n      = in.read(buffer)
    while n >= 0 do
      out.write(buffer, 0, n)
      out.flush()
      n = in.read(buffer)
