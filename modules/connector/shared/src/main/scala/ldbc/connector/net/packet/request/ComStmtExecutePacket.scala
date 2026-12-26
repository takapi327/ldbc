/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.connector.net.packet
package request

import scala.collection.immutable.SortedMap

import scodec.*
import scodec.bits.*
import scodec.codecs.*
import scodec.interop.cats.*

import cats.syntax.all.*

import ldbc.sql.ResultSet

import ldbc.connector.data.*

/**
 * COM_STMT_EXECUTE asks the server to execute a prepared statement as identified by statement_id.
 *
 * It sends the values for the placeholders of the prepared statement (if it contained any) in Binary Protocol Value form.
 * The type of each parameter is made up of two bytes
 *
 * @param statementId
 *   The ID of the prepared statement to execute
 * @param params
 *   The parameters to bind to the prepared statement
 */
case class ComStmtExecutePacket(
  statementId:     Long,
  params:          SortedMap[Int, Parameter],
  enumCursorType:  ComStmtExecutePacket.EnumCursorType,
  queryAttributes: Boolean = true
) extends RequestPacket:

  override protected def encodeBody: Attempt[BitVector] =
    ComStmtExecutePacket.encoder.encode(this)

  override def encode: BitVector = encodeBody.require

  override def toString: String = "COM_STMT_EXECUTE Request"

object ComStmtExecutePacket:

  def apply(
    statementId:          Long,
    params:               SortedMap[Int, Parameter],
    resultSetType:        Int,
    resultSetConcurrency: Int,
    useCursorFetch:       Boolean,
    queryAttributes:      Boolean
  ): ComStmtExecutePacket =
    val enumCursorType = (resultSetType, resultSetConcurrency, useCursorFetch) match {
      case (ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY, false) => EnumCursorType.CURSOR_TYPE_NO_CURSOR
      case (ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY, true)  => EnumCursorType.CURSOR_TYPE_READ_ONLY
      case (ResultSet.TYPE_SCROLL_INSENSITIVE | ResultSet.TYPE_SCROLL_SENSITIVE, ResultSet.CONCUR_READ_ONLY, _) =>
        EnumCursorType.CURSOR_TYPE_NO_CURSOR
      case (ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_UPDATABLE, _) => EnumCursorType.CURSOR_TYPE_NO_CURSOR
      case (ResultSet.TYPE_SCROLL_INSENSITIVE | ResultSet.TYPE_SCROLL_SENSITIVE, ResultSet.CONCUR_UPDATABLE, _) =>
        EnumCursorType.CURSOR_TYPE_NO_CURSOR
      case _ => EnumCursorType.PARAMETER_COUNT_AVAILABLE
    }
    ComStmtExecutePacket(statementId, params, enumCursorType, queryAttributes)

  /**
   * Writes the parameter count as the length-encoded integer the protocol defines, as MySQL Connector/J does. A single
   * byte announced a different count from 251 parameters on, and the server rejected the execution.
   */
  private def lengthEncoded(count: Int): BitVector =
    if count < 251 then BitVector.fromByte(count.toByte)
    else if count <= 65535 then BitVector.fromByte(0xfc.toByte) ++ uint16L.encode(count).require
    else if count <= 16777215 then BitVector.fromByte(0xfd.toByte) ++ uint24L.encode(count).require
    else BitVector.fromByte(0xfe.toByte) ++ int64L.encode(count.toLong).require

  /**
   * Encodes the command as MySQL Connector/J does.
   *
   * The parameter count, and an empty name after each parameter type, are part of the command only when
   * `CLIENT_QUERY_ATTRIBUTES` was agreed (MySQL 8.0.23 and later). A server without query attributes reads whatever
   * follows the iteration count as the parameters themselves, so sending them there shifted every value. Without
   * parameters nothing follows the iteration count, which is also what the 8.0.23 to 8.0.25 servers expect, except
   * that the count is still sent, as zero, when the flags announce it with `PARAMETER_COUNT_AVAILABLE`, as opening a
   * cursor does. That flag means nothing without query attributes, so it is left out then, as Connector/J leaves it.
   */
  val encoder: Encoder[ComStmtExecutePacket] = Encoder { comStmtExecute =>
    val withNames = comStmtExecute.queryAttributes
    val types     = comStmtExecute.params.values.foldLeft(BitVector.empty) { (acc, param) =>
      val typeAndFlag = uint16L.encode(param.columnDataType.code.toInt).require
      acc |+| typeAndFlag |+| (if withNames then BitVector.fromByte(0) else BitVector.empty)
    }

    val values = comStmtExecute.params.values.foldLeft(BitVector.empty) { (acc, param) =>
      acc |+| param.encode
    }

    val paramCount = comStmtExecute.params.size

    val newParamsBindFlag =
      if paramCount == 1 && comStmtExecute.params.values
          .map(_.columnDataType)
          .toSeq
          .contains(ColumnDataType.MYSQL_TYPE_NULL)
      then BitVector(0)
      else BitVector(1)

    val flags =
      if withNames then comStmtExecute.enumCursorType.code
      else (comStmtExecute.enumCursorType.code & ~EnumCursorType.PARAMETER_COUNT_AVAILABLE.code).toShort
    val countAnnounced = (flags & EnumCursorType.PARAMETER_COUNT_AVAILABLE.code) != 0

    val header = BitVector(CommandId.COM_STMT_EXECUTE) |+| uint32L.encode(comStmtExecute.statementId).require |+|
      BitVector(flags) |+| uint32L.encode(1L).require

    val count =
      if withNames && (paramCount > 0 || countAnnounced) then lengthEncoded(paramCount) else BitVector.empty

    val parameters =
      if paramCount == 0 then BitVector.empty
      else
        nullBitmap(comStmtExecute.params.values.map(_.columnDataType).toList) |+|
          newParamsBindFlag |+| types |+| values

    Attempt.successful(header |+| count |+| parameters)
  }

  // @see https://dev.mysql.com/doc/dev/mysql-server/latest/mysql__com_8h.html
  enum EnumCursorType(val code: Short):
    case CURSOR_TYPE_NO_CURSOR     extends EnumCursorType(0)
    case CURSOR_TYPE_READ_ONLY     extends EnumCursorType(9)
    case CURSOR_TYPE_FOR_UPDATE    extends EnumCursorType(2)
    case CURSOR_TYPE_SCROLLABLE    extends EnumCursorType(4)
    case PARAMETER_COUNT_AVAILABLE extends EnumCursorType(8)
