/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.mysql.net.packet
package response

import scala.annotation.switch

import scodec.*
import scodec.codecs.*

import ldbc.mysql.data.CapabilitiesFlags

/**
 * Packet indicating success when [[request.ComStmtPreparePacket]] packet is sent.
 * 
 * @param status
 *   0x00: No error
 * @param statementId
 *   The server assigns a statement ID to the prepared statement. This value is used for subsequent operations using the statement.
 * @param numColumns
 *   The number of columns in the result set.
 * @param numParams
 *   The number of parameters in the prepared statement.
 * @param reserved1
 *   Always 0x00
 * @param warningCount
 *   The number of warnings.
 * @param metadataFollows
 *   Flag specifying if metadata are skipped or not.
 */
case class ComStmtPrepareOkPacket(
  status:          Int,
  statementId:     Long,
  numColumns:      Int,
  numParams:       Int,
  reserved1:       Int,
  warningCount:    Int,
  metadataFollows: Option[Int]
) extends ResponsePacket:

  override def toString: String = "COM_STMT_PREPARE_OK Packet"

object ComStmtPrepareOkPacket:

  /**
   * Reads `metadata_follows`, which the server sends only when `CLIENT_OPTIONAL_RESULTSET_METADATA` is in effect, as
   * the last byte of the packet.
   *
   * The flag is in effect only when both the client and the server have it. MySQL has it but the driver does not ask
   * for it, and MariaDB does not have it, so both send a packet that ends with `warning_count`. The byte is read only
   * when the flag is set and the packet has a byte left, so that the packet is read correctly from either.
   */
  private def metadataFollowsDecoder(capabilityFlags: Set[CapabilitiesFlags]): Decoder[Option[Int]] =
    (bits: scodec.bits.BitVector) =>
      if capabilityFlags.contains(CapabilitiesFlags.CLIENT_OPTIONAL_RESULTSET_METADATA) && bits.size >= 8 then
        int8L.map(Some(_)).decode(bits)
      else Attempt.successful(DecodeResult(None, bits))

  def decoder(capabilityFlags: Set[CapabilitiesFlags]): Decoder[ComStmtPrepareOkPacket | ERRPacket] =
    uint8L.flatMap { status =>
      (status: @switch) match
        case ERRPacket.STATUS => ERRPacket.decoder(capabilityFlags)
        case OKPacket.STATUS  =>
          for
            statementId     <- int32L
            numColumns      <- uint16L
            numParams       <- uint16L
            reserved1       <- int8L
            warningCount    <- uint16L
            metadataFollows <- metadataFollowsDecoder(capabilityFlags)
          yield ComStmtPrepareOkPacket(
            status,
            statementId,
            numColumns,
            numParams,
            reserved1,
            warningCount,
            metadataFollows
          )
    }
