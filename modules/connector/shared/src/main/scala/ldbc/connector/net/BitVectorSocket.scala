/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.connector.net

import scala.concurrent.duration.Duration
import scala.concurrent.duration.FiniteDuration

import scodec.bits.BitVector

import cats.*
import cats.syntax.all.*

import cats.effect.*
import cats.effect.syntax.temporal.*

import fs2.io.net.Socket
import fs2.Chunk

import ldbc.connector.data.CapabilitiesFlags
import ldbc.connector.exception.*
import ldbc.connector.net.packet.response.InitialPacket
import ldbc.connector.net.protocol.Initial

/**
 *  A higher-level `Socket` interface defined in terms of `BitVector`.
 */
trait BitVectorSocket[F[_]]:

  /** Write the specified bits to the socket. */
  def write(bits: BitVector): F[Unit]

  /**
   * Read `nBytes` bytes (not bits!) from the socket, or fail with an exception if EOF is reached
   * before `nBytes` bytes are received.
   */
  def read(nBytes: Int): F[BitVector]

object BitVectorSocket:

  /**
   * Construct a `BitVectorSocket` by wrapping an existing `Socket`.
   *
   * @param socket the underlying `Socket`
   * @group Constructors
   */
  def fromSocket[F[_]](
    socket:      Socket[F],
    readTimeout: Duration,
    carryRef:    Ref[F, Chunk[Byte]]
  )(using F: Temporal[F]): BitVectorSocket[F] = fromSocket(socket, readTimeout, carryRef, LoginDeadline.none[F])

  /**
   * Construct a `BitVectorSocket` whose reads and writes are also bounded by the time left for the handshake.
   *
   * @param socket        the underlying `Socket`
   * @param readTimeout   the per-read timeout (or `Duration.Inf` for none)
   * @param carryRef      holds the bytes read past the last request boundary
   * @param loginDeadline the time left for the handshake, which bounds every read and write until it is finished
   * @group Constructors
   */
  def fromSocket[F[_]](
    socket:        Socket[F],
    readTimeout:   Duration,
    carryRef:      Ref[F, Chunk[Byte]],
    loginDeadline: LoginDeadline[F]
  )(using F: Temporal[F]): BitVectorSocket[F] =
    new BitVectorSocket[F]:

      private val withTimeout: F[Option[Chunk[Byte]]] => F[Option[Chunk[Byte]]] = readTimeout match
        case _: Duration.Infinite   => loginDeadline.bound
        case finite: FiniteDuration => read => loginDeadline.bound(read.timeout(finite))

      private def readUntilN(nBytes: Int, carry: Chunk[Byte]): F[BitVector] =
        if carry.size < nBytes then
          withTimeout(socket.read(8192)).flatMap {
            case Some(bytes) => readUntilN(nBytes, carry ++ bytes)
            case None        => F.raiseError(SQLTimeoutException("Timeout while reading from socket"))
          }
        else
          val (output, remainder) = carry.splitAt(nBytes)
          carryRef.set(remainder).as(output.toBitVector)

      override def write(bits: BitVector): F[Unit] =
        loginDeadline.bound(socket.write(Chunk.byteVector(bits.bytes)))

      override def read(nBytes: Int): F[BitVector] =
        // nb: unsafe for concurrent reads but protected by protocol mutex
        carryRef.get.flatMap(carry => readUntilN(nBytes, carry))

  def apply[F[_]: Temporal](
    sockets:           Resource[F, Socket[F]],
    sequenceIdRef:     Ref[F, Byte],
    initialPacketRef:  Ref[F, Option[InitialPacket]],
    sslOptions:        Option[SSLNegotiation.Options[F]],
    readTimeout:       Duration,
    capabilitiesFlags: Set[CapabilitiesFlags],
    maxAllowedPacket:  Int,
    loginDeadline:     LoginDeadline[F]
  ): Resource[F, BitVectorSocket[F]] =
    val greeting: Socket[F] => F[InitialPacket] = socket =>
      val start = Initial[F](socket, maxAllowedPacket).start
      loginDeadline.bound(readTimeout match
        case _: Duration.Infinite   => start
        case finite: FiniteDuration => start.timeout(finite))
    for
      socket        <- sockets
      initialPacket <- Resource.eval(greeting(socket))
      _             <- Resource.eval(initialPacketRef.set(Some(initialPacket)))
      socket$       <- sslOptions.fold(socket.pure[Resource[F, *]])(option =>
                   SSLNegotiation.negotiateSSL(
                     socket,
                     CapabilitiesFlags.negotiate(capabilitiesFlags, initialPacket.capabilityFlags),
                     option,
                     sequenceIdRef
                   )
                 )
      carryRef <- Resource.eval(Ref[F].of(Chunk.empty[Byte]))
    yield fromSocket(socket$, readTimeout, carryRef, loginDeadline)
