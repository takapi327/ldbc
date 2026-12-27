/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import java.io.{ DataInputStream, InputStream, OutputStream }
import java.net.{ InetAddress, ServerSocket, Socket as JSocket }

import scala.concurrent.duration.*

import cats.effect.{ IO, Resource }

import munit.CatsEffectSuite

import ldbc.sql.{ Connection, SQLException }

import ldbc.catseffect.concurrentIO
import ldbc.mysql.{ MySQLConfig, MySQLDataSource }

/**
 * Tests that `Connection.isValid(timeout)` is bounded by its timeout, as in MySQL Connector/J, which pings the server
 * with `timeout` seconds as the socket read timeout and, when the ping does not come back, gives up on the connection
 * and returns `false`. The timeout used to be ignored, so a server that stopped answering left the call waiting for
 * ever.
 */
class IsValidTest extends CatsEffectSuite:

  /** `COM_PING`, the command byte of the ping packet. */
  private val ComPing: Int = 0x0e

  /**
   * A relay to the MySQL server under test that drops every `COM_PING` the client sends, so that a ping is never
   * answered while every other command still is.
   */
  private def pingSwallowingProxy(upstreamPort: Int): Resource[IO, Int] =
    Resource
      .make(IO.blocking(new ServerSocket(0, 50, InetAddress.getLoopbackAddress)))(s => IO.blocking(s.close()))
      .flatMap { listener =>
        val loop = IO.blocking {
          while !listener.isClosed do
            try
              val client   = listener.accept()
              val upstream = new JSocket("127.0.0.1", upstreamPort)
              daemon(() => pipe(upstream.getInputStream, client.getOutputStream))
              daemon(() => relayDroppingPings(client.getInputStream, upstream.getOutputStream))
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

  private def relayDroppingPings(in: InputStream, out: OutputStream): Unit =
    val data = new DataInputStream(in)
    while true do
      val header = new Array[Byte](4)
      data.readFully(header)
      val length  = (header(0) & 0xff) | ((header(1) & 0xff) << 8) | ((header(2) & 0xff) << 16)
      val payload = new Array[Byte](length)
      data.readFully(payload)
      if !(length == 1 && (payload(0) & 0xff) == ComPing) then
        out.write(header ++ payload)
        out.flush()

  private def pipe(in: InputStream, out: OutputStream): Unit =
    val buffer = new Array[Byte](8192)
    var n      = in.read(buffer)
    while n >= 0 do
      out.write(buffer, 0, n)
      out.flush()
      n = in.read(buffer)

  private def withConnection[A](port: Int)(f: Connection[IO] => IO[A]): IO[A] =
    MySQLDataSource
      .fromConfig[IO](
        MySQLConfig.default
          .setHost("127.0.0.1")
          .setPort(port)
          .setUser("ldbc")
          .setPassword("password")
          .setDatabase("connector_test")
          .setAllowPublicKeyRetrieval(true)
      )
      .getConnection
      .flatMap { case (connection, release) => f(connection).guarantee(release) }

  test("isValid answers true for a live connection") {
    withConnection(13306)(_.isValid(5)).map(assert(_))
  }

  test("isValid gives up after its timeout when the ping is never answered, and the connection is then closed") {
    pingSwallowingProxy(13306).use { port =>
      withConnection(port) { connection =>
        for
          start   <- IO.monotonic
          valid   <- connection.isValid(1).timeout(10.seconds)
          elapsed <- IO.monotonic.map(_ - start)
          closed  <- connection.isClosed()
        yield
          assertEquals(valid, false)
          assert(elapsed < 5.seconds, s"isValid(1) took $elapsed")
          assert(closed, "a connection whose ping went unanswered cannot be used any more")
      }
    }
  }

  test("isValid refuses a negative timeout, as the JDBC specification requires") {
    withConnection(13306)(_.isValid(-1).attempt).map {
      case Left(_: SQLException) => ()
      case other                 => fail(s"expected an SQLException, but got $other")
    }
  }
