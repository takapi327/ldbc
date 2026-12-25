/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.connector.net

import scala.concurrent.duration.Duration
import scala.io.AnsiColor

import scodec.bits.BitVector
import scodec.Decoder

import cats.syntax.all.*

import cats.effect.*
import cats.effect.std.*

import fs2.io.net.Socket
import fs2.Chunk

import ldbc.connector.data.CapabilitiesFlags
import ldbc.connector.exception.PacketTooBigException
import ldbc.connector.net.packet.*
import ldbc.connector.net.packet.response.InitialPacket
import ldbc.connector.net.protocol.parseHeader

/**
 * A higher-level `BitVectorSocket` that speaks in terms of `Packet`.
 */
trait PacketSocket[F[_]]:

  /**
   * Receive the next `ResponsePacket`, or raise an exception if EOF is reached before a complete
   * message arrives.
   */
  def receive[P <: ResponsePacket](decoder: Decoder[P]): F[P]

  /** Send the specified request packet. */
  def send(request: RequestPacket): F[Unit]

  /**
   * Whether the byte stream under this socket is no longer positioned at a packet boundary, because a read or write
   * escaped by error or by cancellation part-way through one, for example on a read timeout.
   *
   * MySQL offers no way to resynchronise, so once this is true the session can only be discarded; it never goes back to
   * false. As in MySQL Connector/J, which closes a connection after any communications failure, the layers above
   * report it as "this connection is closed", so the pool evicts the session instead of handing its late responses to
   * the next borrower.
   *
   * A server-reported `ERR_Packet` is not a transport failure: it decodes successfully and is returned as a value, so it
   * never reaches the recording path.
   */
  def transportFailed: F[Boolean]

object PacketSocket:

  val DEFAULT_MAX_PACKET_SIZE  = 65535    // 64KB (JDBC Driver default)
  val PROTOCOL_MAX_PACKET_SIZE = 16777215 // 16MB (MySQL protocol limit)
  val MIN_PACKET_SIZE          = 0

  def fromBitVectorSocket[F[_]: Concurrent: Console](
    bvs:                BitVectorSocket[F],
    debugEnabled:       Boolean,
    sequenceIdRef:      Ref[F, Byte],
    maxAllowedPacket:   Int,
    transportFailedRef: Ref[F, Boolean]
  ): PacketSocket[F] = new PacketSocket[F]:

    override def transportFailed: F[Boolean] = transportFailedRef.get

    /** Records a transport failure for anything that leaves a packet half-read or half-written. */
    private def guard[A](fa: F[A]): F[A] =
      Concurrent[F].onCancel(fa.onError { case _ => transportFailedRef.set(true) }, transportFailedRef.set(true))

    private def debug(msg: => String): F[Unit] =
      Concurrent[F].whenA(debugEnabled) {
        sequenceIdRef.get.flatMap(id => Console[F].println(s"[$id] $msg"))
      }

    override def receive[P <: ResponsePacket](decoder: Decoder[P]): F[P] =
      guard(for
        header <- bvs.read(4)
        payloadSize = parseHeader(header.toByteArray)
        _       <- validatePacketSize(payloadSize)
        payload <- bvs.read(payloadSize)
        response = decoder.decodeValue(payload).require
        _ <-
          debug(
            s"Client ${ AnsiColor.BLUE }←${ AnsiColor.RESET } Server: ${ AnsiColor.GREEN }$response${ AnsiColor.RESET }"
          )
        _ <- sequenceIdRef.update(_ => ((header.toByteArray(3) + 1) % 256).toByte)
      yield response).onError {
        case t =>
          debug(
            s"Client ${ AnsiColor.BLUE }←${ AnsiColor.RESET } Server: ${ AnsiColor.RED }${ t.getMessage }${ AnsiColor.RESET }"
          )
      }

    private def buildRequest(request: RequestPacket): F[BitVector] =
      sequenceIdRef.get.map(sequenceId =>
        val bits        = request.encode
        val payloadSize = bits.toByteArray.length
        val header      = Chunk(
          payloadSize.toByte,
          ((payloadSize >> 8) & 0xff).toByte,
          ((payloadSize >> 16) & 0xff).toByte,
          sequenceId
        )
        header.toBitVector ++ bits
      )

    override def send(request: RequestPacket): F[Unit] =
      for
        bits <- buildRequest(request)
        _    <-
          debug(
            s"Client ${ AnsiColor.BLUE }→${ AnsiColor.RESET } Server: ${ AnsiColor.YELLOW }$request${ AnsiColor.RESET }"
          )
        _ <- guard(bvs.write(bits))
        _ <- sequenceIdRef.update(sequenceId => ((sequenceId + 1) % 256).toByte)
      yield ()

    private def validatePacketSize(size: Int): F[Unit] =
      if size < MIN_PACKET_SIZE then
        Concurrent[F].raiseError(
          PacketTooBigException(size, maxAllowedPacket)
        )
      else if size > maxAllowedPacket then
        Concurrent[F].raiseError(
          PacketTooBigException(size, maxAllowedPacket)
        )
      else Concurrent[F].unit

  def apply[F[_]: Console: Temporal](
    debug:             Boolean,
    sockets:           Resource[F, Socket[F]],
    sslOptions:        Option[SSLNegotiation.Options[F]],
    sequenceIdRef:     Ref[F, Byte],
    initialPacketRef:  Ref[F, Option[InitialPacket]],
    readTimeout:       Duration,
    capabilitiesFlags: Set[CapabilitiesFlags],
    maxAllowedPacket:  Int,
    loginDeadline:     LoginDeadline[F]
  ): Resource[F, PacketSocket[F]] =
    for
      bvs <- BitVectorSocket(
               sockets,
               sequenceIdRef,
               initialPacketRef,
               sslOptions,
               readTimeout,
               capabilitiesFlags,
               maxAllowedPacket,
               loginDeadline
             )
      transportFailedRef <- Resource.eval(Ref[F].of(false))
    yield fromBitVectorSocket(bvs, debug, sequenceIdRef, maxAllowedPacket, transportFailedRef)
