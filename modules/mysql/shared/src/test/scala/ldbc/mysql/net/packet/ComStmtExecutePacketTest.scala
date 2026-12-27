/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.mysql.net.packet

import scala.collection.immutable.SortedMap

import ldbc.mysql.*
import ldbc.mysql.data.*
import ldbc.mysql.net.packet.request.ComStmtExecutePacket

class ComStmtExecutePacketTest extends FTestPlatform:

  test("ComStmtExecutePacket should start with COM_STMT_EXECUTE command byte (0x17)") {
    val params  = SortedMap(1 -> Parameter.int(1))
    val packet  = ComStmtExecutePacket(1L, params, ComStmtExecutePacket.EnumCursorType.CURSOR_TYPE_NO_CURSOR)
    val encoded = packet.encode
    assertEquals(encoded.take(8).toByte().toInt & 0xff, CommandId.COM_STMT_EXECUTE)
  }

  test(
    "Bug #714: parameter types should be encoded as uint16L (type) + uint8L (unsigned flag) per MySQL binary protocol spec"
  ) {
    // The MySQL binary protocol specifies each parameter descriptor as:
    //   - 2 bytes (uint16L): type code
    //   - 1 byte  (uint8L) : unsigned flag (0x80 = unsigned, 0x00 = signed)
    //   = 3 bytes total per parameter
    //
    // The original implementation used a single uint24L (also 3 bytes), which accidentally
    // produced correct bytes for common type codes but was semantically wrong.
    //
    // We verify by comparing encoded sizes of 1-parameter vs 2-parameter packets.
    // Adding one INT (MYSQL_TYPE_LONG) parameter increases the payload by:
    //
    //   - 0 bits  : null bitmap  (still 1 byte for ≤ 8 params)
    //   - 24 bits : type descriptor (uint16L type + uint8L unsigned_flag = 3 bytes)
    //   - 32 bits : INT value    (uint32L = 4 bytes)
    //   ──────────────────────────────────────────────
    //   = 56 bits total
    val params1 = SortedMap(1 -> Parameter.int(42))
    val params2 = SortedMap(1 -> Parameter.int(42), 2 -> Parameter.int(99))

    val packet1 = ComStmtExecutePacket(1L, params1, ComStmtExecutePacket.EnumCursorType.CURSOR_TYPE_NO_CURSOR)
    val packet2 = ComStmtExecutePacket(1L, params2, ComStmtExecutePacket.EnumCursorType.CURSOR_TYPE_NO_CURSOR)

    val diff = packet2.encode.size - packet1.encode.size

    assertEquals(
      diff,
      56L,
      s"Adding one INT parameter should increase encoded size by 56 bits " +
        s"(24 for type descriptor + 32 for value), but got $diff bits."
    )
  }

  /**
   * With `CLIENT_QUERY_ATTRIBUTES` each parameter descriptor in the type list is the type code, its flag (0x80 for
   * unsigned) and the parameter name as a length-encoded string, empty here. A packet with parameters also carries the
   * parameter count and the new-params-bound flag, one byte each for two parameters, which a packet without parameters
   * leaves out. For two signed INT parameters the type section is then exactly 48 bits.
   */
  test("Bug #714: with query attributes each type descriptor is the type, its flag and an empty name") {
    val params = SortedMap(1 -> Parameter.int(1), 2 -> Parameter.int(2))
    val packet = ComStmtExecutePacket(1L, params, ComStmtExecutePacket.EnumCursorType.CURSOR_TYPE_NO_CURSOR)

    val emptyParams = SortedMap.empty[Int, Parameter]
    val packetEmpty = ComStmtExecutePacket(1L, emptyParams, ComStmtExecutePacket.EnumCursorType.CURSOR_TYPE_NO_CURSOR)

    val countBits      = 8L
    val nullBitmapBits = 8L
    val bindFlagBits   = 8L
    val valueBits      = 64L
    val typeSizeBits   =
      packet.encode.size - packetEmpty.encode.size - countBits - nullBitmapBits - bindFlagBits - valueBits

    assertEquals(
      typeSizeBits,
      48L,
      s"Type section for 2 parameters should be 48 bits (2 × 24 bits: type, flag and an empty name), but got $typeSizeBits bits."
    )
  }

  /**
   * A server without `CLIENT_QUERY_ATTRIBUTES` (MySQL before 8.0.23) reads the null bitmap right after the iteration
   * count, and each type descriptor is only the type and its flag. With two INT parameters the packet grows by the null
   * bitmap (8), the new-params-bound flag (8), two descriptors (32) and two values (64); without parameters it is the
   * command (8), the statement id (32), the flags (8) and the iteration count (32).
   */
  /**
   * The new-params-bound flag says whether the parameter types follow, so it must be set whenever they are sent. A
   * single NULL parameter cleared it while still sending its type, against the protocol. MySQL Connector/J sets the flag
   * whenever it sends the types, and ldbc sends them with every execution.
   */
  test("a single NULL parameter is sent with the new-params-bound flag set, followed by its type") {
    val packet = ComStmtExecutePacket(
      1L,
      SortedMap(1 -> Parameter.NullParameter),
      ComStmtExecutePacket.EnumCursorType.CURSOR_TYPE_NO_CURSOR,
      queryAttributes = false
    )
    val bytes = packet.encode.toByteArray

    // command (1) + statement id (4) + flags (1) + iteration count (4), then the NULL bitmap of one parameter
    val flagIndex = 1 + 4 + 1 + 4 + 1
    assertEquals(bytes(flagIndex).toInt, 1, "the new-params-bound flag")
    assertEquals(bytes.length, flagIndex + 1 + 2, "the flag is followed by the 2-byte type, and a NULL has no value")
  }

  test("without query attributes neither the parameter count nor the parameter names are sent") {
    val params = SortedMap(1 -> Parameter.int(1), 2 -> Parameter.int(2))
    val packet = ComStmtExecutePacket(
      1L,
      params,
      ComStmtExecutePacket.EnumCursorType.CURSOR_TYPE_NO_CURSOR,
      queryAttributes = false
    )
    val packetEmpty = ComStmtExecutePacket(
      1L,
      SortedMap.empty[Int, Parameter],
      ComStmtExecutePacket.EnumCursorType.CURSOR_TYPE_NO_CURSOR,
      queryAttributes = false
    )

    assertEquals(packet.encode.size - packetEmpty.encode.size, 112L)
    assertEquals(packetEmpty.encode.size, 80L)
  }

  /**
   * Opening a cursor sets `PARAMETER_COUNT_AVAILABLE` in the flags, after which a server with query attributes reads a
   * parameter count even when the statement has no parameters, so the count is sent as zero. Without query attributes
   * the flag is left out and nothing follows the iteration count.
   */
  test("a cursor without parameters announces and sends a zero parameter count only with query attributes") {
    val noParams = SortedMap.empty[Int, Parameter]
    val cursor   = ComStmtExecutePacket(1L, noParams, ComStmtExecutePacket.EnumCursorType.CURSOR_TYPE_READ_ONLY)
    val plain    = ComStmtExecutePacket(1L, noParams, ComStmtExecutePacket.EnumCursorType.CURSOR_TYPE_NO_CURSOR)
    assertEquals(cursor.encode.size - plain.encode.size, 8L)

    val withoutAttributes = ComStmtExecutePacket(
      1L,
      noParams,
      ComStmtExecutePacket.EnumCursorType.CURSOR_TYPE_READ_ONLY,
      queryAttributes = false
    )
    val encoded = withoutAttributes.encode
    assertEquals(encoded.size, 80L)
    assertEquals(encoded.drop(40).take(8).toByte().toInt & 0xff, 1)
  }
