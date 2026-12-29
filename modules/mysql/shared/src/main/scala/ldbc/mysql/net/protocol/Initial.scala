/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.mysql.net.protocol

import scodec.bits.BitVector

import ldbc.effect.syntax.*
import ldbc.effect.Concurrent
import ldbc.mysql.exception.{ EofException, PacketTooBigException }
import ldbc.mysql.net.packet.response.{ ERRPacket, InitialPacket }
import ldbc.net.Socket

/**
 * Initial packet is the first packet sent by the server to the client. It contains the server version,
 * connection id, and authentication plugin data. The client uses this information to determine the
 * authentication method to use.
 */
trait Initial[F[_]]:

  def start: F[InitialPacket]

object Initial:

  /**
   * Reads the server's initial handshake packet from `socket`.
   *
   * As MySQL Connector/J reads it through the same packet reader as every later packet, the header and
   * the payload are each read until all their bytes have arrived, a length above `maxAllowedPacket` is
   * refused before the payload is read, and an ERR packet sent in place of the greeting, as when the
   * server refuses the connection, is reported as the server's error.
   *
   * @param socket           the freshly connected socket
   * @param maxAllowedPacket the largest packet the client accepts
   */
  def apply[F[_]](socket: Socket[F], maxAllowedPacket: Int)(using F: Concurrent[F]): Initial[F] =
    new Initial[F]:
      override def start: F[InitialPacket] =
        for
          header <- readFully(4)
          payloadSize = parseHeader(header)
          _ <-
            F.whenA(payloadSize > maxAllowedPacket)(F.raiseError(PacketTooBigException(payloadSize, maxAllowedPacket)))
          payload <- readFully(payloadSize)
          _       <- F.whenA(payload.nonEmpty && (payload(0) & 0xff) == ERRPacket.STATUS)(
                 F.raiseError(rejected(payload))
               )
        yield InitialPacket.decode(payload)

      /**
       * Reads exactly `length` bytes, issuing as many reads as it takes. Each read asks only for the
       * bytes still missing, so nothing past the packet is consumed.
       */
      private def readFully(length: Int): F[Array[Byte]] =
        def loop(acc: Array[Byte]): F[Array[Byte]] =
          if acc.length >= length then F.pure(acc)
          else
            socket.read(length - acc.length).flatMap {
              case Some(bytes) => loop(acc ++ bytes)
              case None        => F.raiseError(EofException(length, acc.length))
            }
        loop(Array.emptyByteArray)

  /**
   * The SQL state MySQL Connector/J gives the errors a server sends in place of the greeting, where the
   * ERR packet carries no SQL state of its own. Other errors fall back to `HY000`, as in Connector/J.
   */
  private val greetingSqlStates: Map[Int, String] = Map(
    1040 -> "08004",
    1043 -> "08S01",
    1053 -> "08S01"
  )

  /** Decodes an ERR packet sent in place of the greeting into the server's error. */
  private def rejected(payload: Array[Byte]): Throwable =
    val packet = ERRPacket.decoder(Set.empty).decodeValue(BitVector(payload.drop(1))).require
    packet.copy(sqlState = Some(greetingSqlStates.getOrElse(packet.errorCode, "HY000"))).toException
