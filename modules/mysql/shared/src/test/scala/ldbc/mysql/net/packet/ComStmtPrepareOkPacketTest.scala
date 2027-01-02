/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.mysql.net.packet

import scodec.bits.BitVector
import scodec.Attempt

import ldbc.mysql.*
import ldbc.mysql.data.*
import ldbc.mysql.net.packet.response.ComStmtPrepareOkPacket

class ComStmtPrepareOkPacketTest extends FTestPlatform:

  test("ComStmtPrepareOkPacket creation and properties") {
    val packet = ComStmtPrepareOkPacket(
      status          = 0x00,
      statementId     = 123456,
      numColumns      = 3,
      numParams       = 2,
      reserved1       = 0,
      warningCount    = 0,
      metadataFollows = Some(0)
    )

    assertEquals(packet.status, 0x00)
    assertEquals(packet.statementId, 123456L)
    assertEquals(packet.numColumns, 3)
    assertEquals(packet.numParams, 2)
    assertEquals(packet.reserved1, 0)
    assertEquals(packet.warningCount, 0)
    assertEquals(packet.metadataFollows, Some(0))
    assertEquals(packet.toString, "COM_STMT_PREPARE_OK Packet")
  }

  /** A COM_STMT_PREPARE_OK of 12 bytes: statement 123456, 3 columns, 2 parameters and no warnings. */
  private val prepareOk: Array[Byte] = Array[Byte](
    0x00, // status (OK)
    0x40,
    0xe2.toByte,
    0x01,
    0x00, // statementId (123456 in little-endian)
    0x03,
    0x00, // numColumns (3)
    0x02,
    0x00, // numParams (2)
    0x00, // reserved1
    0x00,
    0x00 // warningCount (0)
  )

  private def decodePrepareOk(bytes: Array[Byte], capabilityFlags: Set[CapabilitiesFlags]): ComStmtPrepareOkPacket =
    ComStmtPrepareOkPacket.decoder(capabilityFlags).decode(BitVector(bytes)) match
      case Attempt.Successful(decoded) =>
        decoded.value match
          case packet: ComStmtPrepareOkPacket => packet
          case other                          => fail(s"Decoded to incorrect packet type: $other")
      case Attempt.Failure(cause) => fail(s"Decoding failed: $cause")

  test("a server without CLIENT_OPTIONAL_RESULTSET_METADATA, such as MariaDB, sends no metadata_follows") {
    val packet = decodePrepareOk(prepareOk, Set.empty)
    assertEquals(packet.statementId, 123456L)
    assertEquals(packet.numColumns, 3)
    assertEquals(packet.numParams, 2)
    assertEquals(packet.warningCount, 0)
    assertEquals(packet.metadataFollows, None)
  }

  test("metadata_follows is read when CLIENT_OPTIONAL_RESULTSET_METADATA is set and the server sends it") {
    val packet = decodePrepareOk(prepareOk :+ 0x01.toByte, Set(CapabilitiesFlags.CLIENT_OPTIONAL_RESULTSET_METADATA))
    assertEquals(packet.numParams, 2)
    assertEquals(packet.metadataFollows, Some(1))
  }

  test("ComStmtPrepareOkPacket decoder with CLIENT_OPTIONAL_RESULTSET_METADATA") {
    // Create sample packet data without metadataFollows field
    val packetBytes = Array[Byte](
      0x00, // status (OK)
      0x40,
      0xe2.toByte,
      0x01,
      0x00, // statementId (123456 in little-endian)
      0x03,
      0x00, // numColumns (3)
      0x02,
      0x00, // numParams (2)
      0x00, // reserved1
      0x00,
      0x00 // warningCount (0)
      // No metadataFollows field when CLIENT_OPTIONAL_RESULTSET_METADATA is set
    )

    val bitVector       = BitVector(packetBytes)
    val capabilityFlags = Set(CapabilitiesFlags.CLIENT_OPTIONAL_RESULTSET_METADATA)

    val result = ComStmtPrepareOkPacket.decoder(capabilityFlags).decode(bitVector)

    assert(result.isSuccessful)
    result match {
      case Attempt.Successful(decoded) =>
        val packet = decoded.value
        packet match {
          case prepareOkPacket: ComStmtPrepareOkPacket =>
            assertEquals(prepareOkPacket.status, 0x00)
            assertEquals(prepareOkPacket.statementId, 123456L)
            assertEquals(prepareOkPacket.numColumns, 3)
            assertEquals(prepareOkPacket.numParams, 2)
            assertEquals(prepareOkPacket.reserved1, 0)
            assertEquals(prepareOkPacket.warningCount, 0)
            assertEquals(prepareOkPacket.metadataFollows, None)
          case _ => fail("Decoded to incorrect packet type")
        }
      case _ => fail("Decoding failed")
    }
  }
