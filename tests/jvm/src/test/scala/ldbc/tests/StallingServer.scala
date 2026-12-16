/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.tests

import java.io.{ DataInputStream, InputStream }
import java.net.{ InetAddress, ServerSocket, Socket as JSocket }
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*

import cats.effect.{ IO, Resource }

/**
 * Servers that accept the TCP connection and then never finish the MySQL handshake, as a stalled server or a load
 * balancer with no healthy backend does.
 */
object StallingServer:

  /** A peer the server side accepted, and whether the client has since closed it. */
  final class Accepted(val socket: JSocket):
    val closedByClient = new AtomicBoolean(false)

  /**
   * A server that accepts connections and then behaves as `onAccept` says, recording each connection it accepted and
   * noticing when the client closes it.
   */
  def server(onAccept: JSocket => Unit): Resource[IO, (Int, ConcurrentLinkedQueue[Accepted])] =
    Resource
      .make(IO.blocking(new ServerSocket(0, 50, InetAddress.getLoopbackAddress)))(s => IO.blocking(s.close()))
      .flatMap { listener =>
        val accepted = new ConcurrentLinkedQueue[Accepted]()
        val loop     = IO.blocking {
          while !listener.isClosed do
            try
              val socket = listener.accept()
              val peer   = new Accepted(socket)
              accepted.add(peer)
              val thread = new Thread(() =>
                try
                  onAccept(socket)
                  drainUntilClosed(socket.getInputStream)
                  peer.closedByClient.set(true)
                catch case _: Throwable => peer.closedByClient.set(true)
              )
              thread.setDaemon(true)
              thread.start()
            catch case _: Throwable => ()
        }
        Resource
          .make(loop.start)(fiber =>
            IO.blocking {
              listener.close()
              accepted.asScala.foreach(_.socket.close())
            } *> fiber.join.void
          )
          .map(_ => (listener.getLocalPort, accepted))
      }

  private def drainUntilClosed(in: InputStream): Unit =
    val buffer = new Array[Byte](1024)
    while in.read(buffer) >= 0 do ()

  /** A server that accepts the TCP connection and never sends anything. */
  val silent: Resource[IO, (Int, ConcurrentLinkedQueue[Accepted])] = server(_ => ())

  /**
   * A server that relays the greeting of the real MySQL server and then goes silent, so that the client gets as far as
   * authentication, or as the TLS negotiation when it asks for TLS, and is never answered.
   */
  val greetingOnly: Resource[IO, (Int, ConcurrentLinkedQueue[Accepted])] = server { client =>
    val upstream = new JSocket("127.0.0.1", 13306)
    val in       = new DataInputStream(upstream.getInputStream)
    val header   = new Array[Byte](4)
    in.readFully(header)
    val length  = (header(0) & 0xff) | ((header(1) & 0xff) << 8) | ((header(2) & 0xff) << 16)
    val payload = new Array[Byte](length)
    in.readFully(payload)
    client.getOutputStream.write(header ++ payload)
    client.getOutputStream.flush()
  }

  /** Waits until every accepted connection has been closed by the client, for at most `timeout`. */
  def awaitAllClosed(accepted: ConcurrentLinkedQueue[Accepted], timeout: FiniteDuration): IO[Boolean] =
    def loop: IO[Boolean] =
      IO(accepted.asScala.toList).flatMap { peers =>
        if peers.nonEmpty && peers.forall(_.closedByClient.get) then IO.pure(true)
        else IO.sleep(50.milliseconds) *> loop
      }
    loop.timeoutTo(timeout, IO.pure(false))

