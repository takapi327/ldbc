/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.connector.net.packet

import scodec.bits.{ BitVector, ByteVector }
import scodec.Attempt

import ldbc.connector.*
import ldbc.connector.data.*
import ldbc.connector.net.packet.response.*

class ResultSetRowPacketTest extends FTestPlatform:

  test("ResultSetRowPacket rawBytes and toString") {
    val rawBytes  = Array[Byte](0x01, '1'.toByte)
    val rowPacket = ResultSetRowPacket.TextImpl(rawBytes)

    assert(rowPacket.rawBytes.sameElements(rawBytes))
    assertEquals(rowPacket.toString, "ProtocolText::ResultSetRow")
  }

  test("ResultSetRowPacket decoder with simple values") {
    // Create sample packet data that would be received from server
    val packetBytes = Array[Byte](
      0x01,
      '1', // first column: value "1"
      0x04,
      'J',
      'o',
      'h',
      'n', // second column: value "John"
      0x03,
      'D',
      'o',
      'e',         // third column: value "Doe"
      0xfb.toByte, // fourth column: NULL value
      0x02,
      '3',
      '0' // fifth column: value "30"
    )

    val bitVector       = BitVector(packetBytes)
    val capabilityFlags = Set(CapabilitiesFlags.CLIENT_PROTOCOL_41)

    val result = textResultSetRowDecoder(capabilityFlags).decode(bitVector)

    assert(result.isSuccessful)
    result match {
      case Attempt.Successful(decoded) =>
        decoded.value match {
          case rowPacket: ResultSetRowPacket =>
            assert(rowPacket.rawBytes.sameElements(packetBytes))
            // Verify column extraction
            assertEquals(
              TextColumnValueDecoder.extractColumn(rowPacket.rawBytes, 0, Vector.empty).map(new String(_, "UTF-8")),
              Some("1")
            )
            assertEquals(
              TextColumnValueDecoder.extractColumn(rowPacket.rawBytes, 1, Vector.empty).map(new String(_, "UTF-8")),
              Some("John")
            )
            assertEquals(
              TextColumnValueDecoder.extractColumn(rowPacket.rawBytes, 2, Vector.empty).map(new String(_, "UTF-8")),
              Some("Doe")
            )
            assertEquals(TextColumnValueDecoder.extractColumn(rowPacket.rawBytes, 3, Vector.empty), None)
            assertEquals(
              TextColumnValueDecoder.extractColumn(rowPacket.rawBytes, 4, Vector.empty).map(new String(_, "UTF-8")),
              Some("30")
            )
          case _ => fail("Expected ResultSetRowPacket but got something else")
        }
      case _ => fail("Decoding failed")
    }
  }

  test("ResultSetRowPacket decoder with length-encoded strings") {
    // Create sample packet data with length-encoded strings
    val longString  = "a" * 300 // String that exceeds 251 chars
    val packetBytes = Array.concat(
      Array[Byte](0x01, '1'), // first column: value "1"
      Array[Byte](0xfc.toByte) ++ Array[Byte](0x2c, 0x01), // length indicator for 300 bytes (0x012c)
      longString.getBytes(), // actual 300 bytes of data
      Array[Byte](0xfb.toByte), // NULL value
      Array[Byte](0x03, '1', '0', '0') // value "100"
    )

    val bitVector       = BitVector(packetBytes)
    val capabilityFlags = Set(CapabilitiesFlags.CLIENT_PROTOCOL_41)

    val result = textResultSetRowDecoder(capabilityFlags).decode(bitVector)

    assert(result.isSuccessful)
    result match {
      case Attempt.Successful(decoded) =>
        decoded.value match {
          case rowPacket: ResultSetRowPacket =>
            assertEquals(
              TextColumnValueDecoder.extractColumn(rowPacket.rawBytes, 0, Vector.empty).map(new String(_, "UTF-8")),
              Some("1")
            )
            assertEquals(
              TextColumnValueDecoder.extractColumn(rowPacket.rawBytes, 1, Vector.empty).map(new String(_, "UTF-8")),
              Some(longString)
            )
            assertEquals(TextColumnValueDecoder.extractColumn(rowPacket.rawBytes, 2, Vector.empty), None)
            assertEquals(
              TextColumnValueDecoder.extractColumn(rowPacket.rawBytes, 3, Vector.empty).map(new String(_, "UTF-8")),
              Some("100")
            )
          case _ => fail("Expected ResultSetRowPacket but got something else")
        }
      case _ => fail("Decoding failed")
    }
  }

  test("ResultSetRowPacket decoder with non-ASCII characters") {
    // Test with Japanese characters
    val japaneseText = "こんにちは世界"
    val bytesLength  = japaneseText.getBytes("UTF-8").length.toByte
    val packetBytes  = Array.concat(
      Array[Byte](0x01, '1'),                                    // first column: value "1"
      Array[Byte](bytesLength) ++ japaneseText.getBytes("UTF-8") // Japanese text
    )

    val bitVector       = BitVector(packetBytes)
    val capabilityFlags = Set(CapabilitiesFlags.CLIENT_PROTOCOL_41)

    val result = textResultSetRowDecoder(capabilityFlags).decode(bitVector)

    assert(result.isSuccessful)
    result match {
      case Attempt.Successful(decoded) =>
        decoded.value match {
          case rowPacket: ResultSetRowPacket =>
            assertEquals(
              TextColumnValueDecoder.extractColumn(rowPacket.rawBytes, 0, Vector.empty).map(new String(_, "UTF-8")),
              Some("1")
            )
            assertEquals(
              TextColumnValueDecoder.extractColumn(rowPacket.rawBytes, 1, Vector.empty).map(new String(_, "UTF-8")),
              Some(japaneseText)
            )
          case _ => fail("Expected ResultSetRowPacket but got something else")
        }
      case _ => fail("Decoding failed")
    }
  }

  private val protocol41 = Set(CapabilitiesFlags.CLIENT_PROTOCOL_41)

  private def decodeTerminator(body: Array[Byte]): EOFPacket =
    val bits   = ByteVector(Array[Byte](0xfe.toByte) ++ body).toBitVector
    val result = GenericResponsePackets.decoder(protocol41).decodeValue(bits)
    result.require match
      case eof: EOFPacket => eof
      case other          => fail(s"expected the packet that ends a result set, got $other")

  test("an EOF packet reports its warning count and status flags") {
    val eof = decodeTerminator(Array[Byte](0x07, 0x00, 0x02, 0x02))
    assertEquals(eof.warnings, Some(7))
    assertEquals(
      eof.statusFlags,
      Set(ServerStatusFlags.SERVER_STATUS_AUTOCOMMIT, ServerStatusFlags.SERVER_STATUS_NO_BACKSLASH_ESCAPES),
      "0x0202 carries bit 1 and bit 9"
    )
  }

  test("the OK packet that replaces EOF reports the same two values") {
    val ok = decodeTerminator(Array[Byte](0x00, 0x00, 0x02, 0x02, 0x07, 0x00))
    assertEquals(ok.warnings, Some(7))
    assertEquals(
      ok.statusFlags,
      Set(ServerStatusFlags.SERVER_STATUS_AUTOCOMMIT, ServerStatusFlags.SERVER_STATUS_NO_BACKSLASH_ESCAPES),
      "the flags sit past two length-encoded integers in this layout"
    )
  }

  test("a status flag above the first four bits survives") {
    val eof = decodeTerminator(Array[Byte](0x00, 0x00, 0x00, 0x02))
    assertEquals(
      eof.statusFlags,
      Set(ServerStatusFlags.SERVER_STATUS_NO_BACKSLASH_ESCAPES),
      "0x0200 is bit 9 alone, which does not fit in half a byte"
    )
  }

  test("a warning count past 15 is not truncated") {
    val eof = decodeTerminator(Array[Byte](0x2c, 0x01, 0x00, 0x00))
    assertEquals(eof.warnings, Some(300), "reading only the low four bits would report 12")
  }

  test("a warning count at the two-byte maximum is reported in full") {
    val eof = decodeTerminator(Array[Byte](0xff.toByte, 0xff.toByte, 0x00, 0x00))
    assertEquals(eof.warnings, Some(65535))
  }

  test("the boundary between the two layouts is the body size") {
    val fourBytes = decodeTerminator(Array[Byte](0x07, 0x00, 0x02, 0x00))
    assertEquals(fourBytes.warnings, Some(7), "four bytes is the EOF layout, so warnings come first")

    val sixBytes = decodeTerminator(Array[Byte](0x07, 0x00, 0x02, 0x00, 0x09, 0x00))
    assertEquals(
      sixBytes.warnings,
      Some(9),
      "the smallest OK layout opens with two length-encoded integers, so warnings come last"
    )
  }

  test("a body too short to hold either layout is refused") {
    val bits   = ByteVector(Array[Byte](0xfe.toByte, 0x07)).toBitVector
    val result = GenericResponsePackets.decoder(protocol41).decodeValue(bits)
    assert(result.isFailure, s"a two-byte body matches neither layout, but got $result")
  }

  test("without CLIENT_PROTOCOL_41 the packet carries neither value") {
    val bits   = ByteVector(Array[Byte](0xfe.toByte)).toBitVector
    val result = GenericResponsePackets.decoder(Set.empty[CapabilitiesFlags]).decodeValue(bits)
    result.require match
      case eof: EOFPacket =>
        assertEquals(eof.warnings, None)
        assertEquals(eof.statusFlags, Set.empty[ServerStatusFlags])
      case other => fail(s"expected an EOF packet, got $other")
  }
