/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import java.io.{ DataInputStream, InputStream, OutputStream }
import java.net.{ InetAddress, ServerSocket, Socket as JSocket }

import cats.effect.{ IO, Resource }

/**
 * A relay to the MySQL server under test that hides capabilities from both sides, so the session behaves as it would
 * against a server or proxy that does not support them: the flags are cleared from the capabilities the server
 * announces in its greeting and from the capabilities the client sends back.
 *
 * By default it hides `CLIENT_DEPRECATE_EOF`, as MySQL before 5.7.5 lacks it, and the server then ends column
 * definitions and result sets with EOF packets. [[QueryAttributes]] stands in for MySQL before 8.0.23.
 *
 * Only plaintext sessions can be relayed this way, because the client's capabilities travel inside the TLS session
 * otherwise.
 */
object EofDowngradingProxy:

  /** `CLIENT_DEPRECATE_EOF`, bit 24 of the capability flags. */
  val DeprecateEof: Int = 1 << 24

  /** `CLIENT_QUERY_ATTRIBUTES`, bit 27 of the capability flags. */
  val QueryAttributes: Int = 1 << 27

  /**
   * Starts the relay in front of `127.0.0.1:upstreamPort` and returns the port it listens on.
   *
   * @param hidden the capability flags to hide from both sides
   */
  def apply(upstreamPort: Int, hidden: Int = DeprecateEof): Resource[IO, Int] =
    Resource
      .make(IO.blocking(new ServerSocket(0, 50, InetAddress.getLoopbackAddress)))(s => IO.blocking(s.close()))
      .flatMap { listener =>
        val loop = IO.blocking {
          while !listener.isClosed do
            try
              val client = listener.accept()
              daemon(() => relay(client, new JSocket("127.0.0.1", upstreamPort), hidden))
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

  private def relay(client: JSocket, upstream: JSocket, hidden: Int): Unit =
    daemon { () =>
      val (header, greeting) = readPacket(upstream.getInputStream)
      clearInGreeting(greeting, hidden)
      client.getOutputStream.write(header ++ greeting)
      pipe(upstream.getInputStream, client.getOutputStream)
      client.close()
    }
    val (header, response) = readPacket(client.getInputStream)
    (0 until 4).foreach(i => response(i) = (response(i) & ~(hidden >>> (8 * i))).toByte)
    upstream.getOutputStream.write(header ++ response)
    pipe(client.getInputStream, upstream.getOutputStream)
    upstream.close()

  /**
   * Clears the flags in the greeting's capability flags. The lower half follows the NUL-terminated server version, the
   * 4-byte thread id, 8 bytes of scramble and a filler byte; the upper half follows the character set and the status.
   */
  private def clearInGreeting(greeting: Array[Byte], hidden: Int): Unit =
    val versionEnd = greeting.indexOf(0.toByte, 1)
    val lowerFlags = versionEnd + 1 + 4 + 8 + 1
    val upperFlags = lowerFlags + 2 + 1 + 2
    greeting(lowerFlags)     = (greeting(lowerFlags) & ~hidden).toByte
    greeting(lowerFlags + 1) = (greeting(lowerFlags + 1) & ~(hidden >>> 8)).toByte
    greeting(upperFlags)     = (greeting(upperFlags) & ~(hidden >>> 16)).toByte
    greeting(upperFlags + 1) = (greeting(upperFlags + 1) & ~(hidden >>> 24)).toByte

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
