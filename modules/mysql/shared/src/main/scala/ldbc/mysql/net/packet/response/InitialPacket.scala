/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.mysql.net.packet
package response

import java.nio.charset.StandardCharsets.UTF_8

import ldbc.mysql.data.*
import ldbc.mysql.util.Version

/**
 * Initial packet sent by the server to the client.
 *
 * @param protocolVersion The protocol version.
 * @param serverVersion The server version.
 * @param threadId The thread ID.
 * @param capabilityFlags The capability flags.
 * @param characterSet The character set.
 * @param statusFlags The status flags are a bit-field.
 * @param scrambleBuff The scramble buffer.
 * @param authPlugin The authentication plugin.
 * @param vendor The server product, MySQL or MariaDB.
 * @param productVersion The version the server reports. For MySQL it is `serverVersion`; for MariaDB
 *   it is the MariaDB version, while `serverVersion` is the MySQL version MariaDB is compared as.
 */
case class InitialPacket(
  protocolVersion: Int,
  serverVersion:   Version,
  threadId:        Int,
  capabilityFlags: Set[CapabilitiesFlags],
  characterSet:    Int,
  statusFlags:     Set[ServerStatusFlags],
  scrambleBuff:    Array[Byte],
  authPlugin:      String,
  vendor:          InitialPacket.Vendor = InitialPacket.Vendor.MySQL,
  productVersion:  Version              = Version(0, 0, 0)
) extends ResponsePacket:

  override def toString: String = "InitialPacket"

object InitialPacket:

  /** The server product. */
  enum Vendor(val productName: String):
    case MySQL   extends Vendor("MySQL")
    case MariaDB extends Vendor("MariaDB")

  /**
   * The MySQL version MariaDB is compared as by the checks of MySQL versions in the driver.
   *
   * MariaDB numbers its versions 10, 11 and later, which would compare as newer than MySQL 8.0 and
   * turn on MySQL-only behaviour, such as the utf8mb4_0900_ai_ci collation at the handshake. MariaDB
   * behaves as MySQL 5.7 for those checks: it has fractional seconds, but not that collation.
   */
  private[ldbc] val MariaDBComparedAs: Version = Version(5, 7, 0)

  /**
   * Reads the server version of the initial handshake into the product, the version the driver
   * compares as a MySQL version, and the version the server reports.
   *
   * MariaDB is recognized by "-MariaDB" in the version. MariaDB 10 prefixes its version with
   * "5.5.5-", which is removed. A version that cannot be read is MySQL 0.0.0, as before.
   */
  private[ldbc] def parseServerVersion(raw: String): (Vendor, Version, Version) =
    if raw.contains("MariaDB") then
      val reported = Version(raw.stripPrefix("5.5.5-")).getOrElse(Version(0, 0, 0))
      (Vendor.MariaDB, MariaDBComparedAs, reported)
    else
      val reported = Version(raw).getOrElse(Version(0, 0, 0))
      (Vendor.MySQL, reported, reported)

  def decode(bytes: Array[Byte]): InitialPacket =
    var offset = 0

    val protocolVersion = bytes(offset)
    offset += 1

    val serverVersionEnd = bytes.indexWhere(_ == 0, offset)
    val serverVersion    = new String(bytes.slice(offset, serverVersionEnd), UTF_8)
    offset = serverVersionEnd + 1

    val threadId = (bytes(offset + 3) & 0xff) << 24 |
      (bytes(offset + 2) & 0xff) << 16 |
      (bytes(offset + 1) & 0xff) << 8 |
      (bytes(offset) & 0xff)
    offset += 4

    val authPluginDataPart1 = bytes.slice(offset, offset + 8)
    offset += 8

    offset += 1 // Skip filter [0x00]

    val capabilityFlagsLower = (bytes(offset + 1) & 0xff) << 8 | (bytes(offset) & 0xff)
    offset += 2

    val characterSet = bytes(offset)
    offset += 1

    val statusFlags = (bytes(offset + 1) & 0xff) << 8 | (bytes(offset) & 0xff)
    offset += 2

    val capabilityFlagsUpper = (bytes(offset + 1) & 0xff) << 8 | (bytes(offset) & 0xff)
    offset += 2

    val capabilityFlags: Int = (capabilityFlagsUpper << 16) | capabilityFlagsLower

    val (authPluginDataPart2Length, newOffset) =
      if (capabilityFlags & (1 << 19)) != 0 then (bytes(offset) & 0xff, offset + 1)
      else (0, offset)
    offset = newOffset

    offset += 10 // Skip reserved bytes (10 bytes)

    val authPluginDataPart2Length2 = math.max(13, authPluginDataPart2Length - 8)
    val authPluginDataPart2        = bytes.slice(offset, offset + authPluginDataPart2Length2)
    offset += authPluginDataPart2Length2

    val authPluginName = if (capabilityFlags & (1 << 19)) != 0 then
      val end = bytes.indexWhere(_ == 0, offset)
      new String(bytes.slice(offset, end), UTF_8)
    else ""

    val (vendor, version, productVersion) = parseServerVersion(serverVersion)

    InitialPacket(
      protocolVersion = protocolVersion & 0xff,
      serverVersion   = version,
      threadId        = threadId,
      capabilityFlags = CapabilitiesFlags(capabilityFlags),
      characterSet    = characterSet & 0xff,
      statusFlags     = ServerStatusFlags(statusFlags),
      scrambleBuff    = authPluginDataPart1 ++ authPluginDataPart2.dropRight(1),
      authPlugin      = authPluginName,
      vendor          = vendor,
      productVersion  = productVersion
    )
