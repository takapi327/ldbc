/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.net

import scala.concurrent.{ ExecutionContext, Future, Promise }
import scala.concurrent.duration.*
import scala.scalajs.js
import scala.scalajs.js.typedarray.Uint8Array

import ldbc.fx.concurrentFx
import ldbc.fx.Fx

/**
 * Tests that the node transport takes in only as much as it is asked to read.
 *
 * Regression guard for the finding that every `data` event was appended to the read buffer with no limit: a peer that
 * kept sending while nothing read grew the client's memory without bound, outside any `maxAllowedPacket` check, and
 * each append and each read copied the whole buffer. As with MySQL Connector/J on a blocking socket, unread data must
 * stay in the operating system's receive buffer, where TCP flow control stops the sender, so the socket is paused once
 * enough is buffered and resumed as reads drain it.
 */
class NodeReadBackpressureTest extends munit.FunSuite:

  override val munitTimeout: Duration = 60.seconds

  private val engine = ldbc.net.IoEngine.fromRaw[Fx](PlatformRawEngine.global)

  private given ExecutionContext = munitExecutionContext

  private lazy val netModule = js.Dynamic.global.require("net")

  private val total = 32 * 1024 * 1024

  private def toFuture[A](fx: Fx[A]): Future[A] =
    val promise = Promise[A]()
    fx.unsafeRun(result => promise.complete(result.toTry))
    promise.future

  private def sleep(ms: Int): Future[Unit] =
    val promise = Promise[Unit]()
    js.timers.setTimeout(ms.toDouble)(promise.success(()))
    promise.future

  /** Starts a server that sends `total` bytes of a known pattern as soon as a client connects. */
  private def startFloodServer(): Future[(Int, js.Dynamic)] =
    val ready  = Promise[Int]()
    val server = netModule.createServer(((sock: js.Dynamic) => {
      val payload = new Uint8Array(total)
      var i       = 0
      while i < total do
        payload(i) = (i % 251).toShort
        i += 1
      sock.on("error", ((_: js.Dynamic) => ()): js.Function1[js.Dynamic, Unit])
      sock.write(payload)
      ()
    }): js.Function1[js.Dynamic, Unit])
    server.listen(0, (() => ready.success(server.address().port.asInstanceOf[Int])): js.Function0[Unit])
    ready.future.map(port => (port, server))

  private def nodeSocket(socket: Socket[Fx]): js.Dynamic =
    socket match
      case backed: RawBackedSocket =>
        backed.underlying match
          case node: NodeRawSocket => node.underlying
          case other               => fail(s"not a node socket: $other")
      case other => fail(s"not a raw-backed socket: $other")

  /** Reads until `remaining` bytes have arrived, checking each byte against the pattern the server sent. */
  private def readAll(socket: Socket[Fx], offset: Int, remaining: Int): Fx[Int] =
    if remaining == 0 then Fx.pure(offset)
    else
      socket.read(65536).flatMap {
        case None        => Fx.pure(offset)
        case Some(bytes) =>
          var i = 0
          while i < bytes.length do
            if (bytes(i) & 0xff) != (offset + i) % 251 then
              throw new AssertionError(s"byte ${ offset + i } was ${ bytes(i) & 0xff }, not ${ (offset + i) % 251 }")
            i += 1
          readAll(socket, offset + bytes.length, remaining - bytes.length)
      }

  test("a socket nobody reads stops taking in data, and reading it afterwards delivers everything in order"):
    startFloodServer().flatMap {
      case (port, server) =>
        toFuture(engine.connect("127.0.0.1", port, 5.seconds)).flatMap { socket =>
          val node = nodeSocket(socket)
          sleep(1000)
            .flatMap { _ =>
              val takenIn = node.bytesRead.asInstanceOf[Double].toLong
              assert(
                takenIn < total / 2,
                s"the client took in $takenIn of $total bytes nobody asked for; unread data must stay with TCP"
              )
              assert(node.isPaused().asInstanceOf[Boolean], "the socket should be paused while nobody reads")
              toFuture(readAll(socket, 0, total)).map { received =>
                assertEquals(received, total, "every byte the server sent must still arrive once reading resumes")
              }
            }
            .andThen(_ => toFuture(socket.close()).andThen(_ => server.close()))
        }
    }
