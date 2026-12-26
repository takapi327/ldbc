/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.connector.net.packet
package response

import scodec.*
import scodec.codecs.*

import ldbc.connector.data.CapabilitiesFlags

/**
 * A packet that contains the number of columns in the result set.
 * 
 * @param size
 *   the number of columns in the result set
 */
case class ColumnsNumberPacket(size: Int) extends ResponsePacket:

  override def toString: String = "ColumnsNumber Packet"

object ColumnsNumberPacket:

  /**
   * Decodes the first packet of the response to a query: an OK packet, an error, or the number of columns of the result
   * set that follows.
   *
   * The number of columns is a length-encoded integer, as MySQL Connector/J reads it, so a result set of 251 columns or
   * more is announced with a `0xFC` prefix and two bytes. Reading only the first byte took that prefix for the count,
   * and the client then read the wrong number of column definitions and every later response out of place.
   */
  def decoder(capabilityFlags: Set[CapabilitiesFlags]): Decoder[ColumnsNumberPacket | OKPacket | ERRPacket] =
    uint8.flatMap { status =>
      status match
        case OKPacket.STATUS  => OKPacket.decoder(capabilityFlags)
        case ERRPacket.STATUS => ERRPacket.decoder(capabilityFlags)
        case 0xfb             => fail(Err("LOCAL INFILE requests are not supported"))
        case 0xfc             => uint16L.flatMap(count => checked(count.toLong))
        case 0xfd             => uint24L.flatMap(count => checked(count.toLong))
        case 0xfe             => int64L.flatMap(checked)
        case value            => checked(value.toLong)
    }

  /**
   * Accepts a column count the protocol allows, from 1 to 65,535, as MySQL Connector/J does (`MAX_COLUMN_COUNT`), so a
   * count read wrongly fails here instead of sending the client after column definitions that are not there.
   */
  private def checked(count: Long): Decoder[ColumnsNumberPacket] =
    if count < 1 || count > MAX_COLUMN_COUNT then fail(Err(s"Invalid result set column count: $count"))
    else Decoder.pure(ColumnsNumberPacket(count.toInt))

  /** The largest number of columns a result set can have. */
  val MAX_COLUMN_COUNT: Int = 65535
