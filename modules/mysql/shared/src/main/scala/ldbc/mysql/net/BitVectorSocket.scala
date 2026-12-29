/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.mysql.net

import scala.concurrent.duration.Duration
import scala.concurrent.duration.FiniteDuration

import scodec.bits.{ BitVector, ByteVector }

import ldbc.effect.{ Concurrent, Ref, Resource }
import ldbc.effect.syntax.*
import ldbc.mysql.data.CapabilitiesFlags
import ldbc.mysql.exception.EofException
import ldbc.mysql.net.packet.response.InitialPacket
import ldbc.mysql.net.protocol.Initial
import ldbc.net.{ Socket, TlsUpgrade }

/**
 * A higher-level [[ldbc.net.Socket]] interface defined in terms of `BitVector`, carrying leftover
 * bytes between reads so callers can request an exact number of bytes.
 */
trait BitVectorSocket[F[_]]:

  /** Writes the specified bits to the socket. */
  def write(bits: BitVector): F[Unit]

  /**
   * Reads `nBytes` bytes (not bits!) from the socket, failing if end-of-stream is reached before
   * `nBytes` bytes are received.
   */
  def read(nBytes: Int): F[BitVector]

object BitVectorSocket:

  /**
   * Wraps an existing [[ldbc.net.Socket]] as a [[BitVectorSocket]].
   *
   * @param socket      the underlying socket
   * @param readTimeout the per-read timeout (or `Duration.Inf` for none)
   * @param carryRef    holds the bytes read past the last request boundary
   */
  def fromSocket[F[_]](socket: Socket[F], readTimeout: Duration, carryRef: Ref[F, ByteVector])(using
    F: Concurrent[F]
  ): BitVectorSocket[F] = fromSocket(socket, readTimeout, carryRef, LoginDeadline.none[F])

  /**
   * Wraps an existing [[ldbc.net.Socket]] as a [[BitVectorSocket]] whose reads are also bounded by the time left for the
   * handshake.
   *
   * @param socket        the underlying socket
   * @param readTimeout   the per-read timeout (or `Duration.Inf` for none)
   * @param carryRef      holds the bytes read past the last request boundary
   * @param loginDeadline the time left for the handshake, which bounds every read until it is finished
   */
  def fromSocket[F[_]](
    socket:        Socket[F],
    readTimeout:   Duration,
    carryRef:      Ref[F, ByteVector],
    loginDeadline: LoginDeadline[F]
  )(using F: Concurrent[F]): BitVectorSocket[F] =
    new BitVectorSocket[F]:

      private val withTimeout: F[Option[Array[Byte]]] => F[Option[Array[Byte]]] = readTimeout match
        case _: Duration.Infinite   => loginDeadline.bound
        case finite: FiniteDuration => read => loginDeadline.bound(read.timeout(finite))

      /**
       * Accumulates reads until `nBytes` are available, carrying any surplus over to the next call.
       *
       * A `None` from the socket is end of stream — the peer closed — which is reported as an
       * [[ldbc.mysql.exception.EofException]] rather than a timeout so the two stay distinguishable.
       */
      private def readUntilN(nBytes: Int, carry: ByteVector): F[BitVector] =
        if carry.size < nBytes.toLong then
          withTimeout(socket.read(8192)).flatMap {
            case Some(bytes) => readUntilN(nBytes, carry ++ ByteVector(bytes))
            case None        => F.raiseError(EofException(nBytes, carry.size.toInt))
          }
        else
          val (output, remainder) = carry.splitAt(nBytes.toLong)
          carryRef.set(remainder).as(output.toBitVector)

      override def write(bits: BitVector): F[Unit] =
        socket.write(bits.bytes.toArray)

      override def read(nBytes: Int): F[BitVector] =
        carryRef.get.flatMap(carry => readUntilN(nBytes, carry))

  /**
   * Builds a [[BitVectorSocket]] over a connected socket: reads the initial handshake packet,
   * optionally upgrades to TLS, and prepares the carry buffer.
   *
   * @param sockets           the socket resource
   * @param sequenceIdRef     the MySQL packet sequence id
   * @param initialPacketRef  receives the server's initial packet
   * @param sslOptions        TLS negotiation options, if TLS is requested
   * @param readTimeout       the per-read timeout, which also bounds waiting for the greeting
   * @param capabilitiesFlags the negotiated capability flags
   * @param maxAllowedPacket  the largest packet the client accepts, which bounds the greeting as every later packet
   * @param loginDeadline     the time left for the handshake, which bounds the greeting, the TLS negotiation and every
   *                          read until it is finished
   */
  def apply[F[_]](
    sockets:           Resource[F, Socket[F]],
    sequenceIdRef:     Ref[F, Byte],
    initialPacketRef:  Ref[F, Option[InitialPacket]],
    sslOptions:        Option[SSLNegotiation.Options[F]],
    readTimeout:       Duration,
    capabilitiesFlags: Set[CapabilitiesFlags],
    maxAllowedPacket:  Int,
    loginDeadline:     LoginDeadline[F]
  )(using F: Concurrent[F], tls: TlsUpgrade[F]): Resource[F, BitVectorSocket[F]] =
    val greeting: Socket[F] => F[InitialPacket] = socket =>
      val start = Initial(socket, maxAllowedPacket).start
      loginDeadline.bound(readTimeout match
        case _: Duration.Infinite   => start
        case finite: FiniteDuration => start.timeout(finite))
    for
      raw <- sockets
      phased = TransportErrors.phased(raw)
      initialPacket <- Resource.eval(greeting(phased.socket))
      _             <- Resource.eval(initialPacketRef.set(Some(initialPacket)))
      upgraded      <- sslOptions.fold(Resource.pure(phased.socket))(option =>
                    SSLNegotiation.negotiateSSL(
                      phased.socket,
                      CapabilitiesFlags.negotiate(capabilitiesFlags, initialPacket.capabilityFlags),
                      option,
                      sequenceIdRef,
                      loginDeadline
                    )
                  )
      _        <- Resource.eval(F.delay(phased.markEstablished()))
      carryRef <- Resource.eval(Ref.of[F, ByteVector](ByteVector.empty))
    yield fromSocket(upgraded, readTimeout, carryRef, loginDeadline)
