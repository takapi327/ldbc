/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.mysql.net

import java.nio.charset.StandardCharsets

import scala.collection.immutable.ListMap
import scala.concurrent.duration.*

import scodec.{ Attempt, Decoder, Err }
import scodec.bits.BitVector

import ldbc.sql.{ SQLException, SQLInvalidAuthorizationSpecException, SQLTimeoutException }
import ldbc.sql.Attribute

import ldbc.authentication.plugin.*
import ldbc.effect.{ Concurrent, Ref, Resource }
import ldbc.effect.syntax.*
import ldbc.mysql.authenticator.{ CachingSha2PasswordPlugin, MysqlNativePasswordPlugin, Sha256PasswordPlugin }
import ldbc.mysql.data.*
import ldbc.mysql.net.packet.*
import ldbc.mysql.net.packet.request.*
import ldbc.mysql.net.packet.response.*
import ldbc.mysql.net.protocol.*
import ldbc.mysql.telemetry.MysqlTelemetryAttribute
import ldbc.mysql.util.Version
import ldbc.net.{ Socket, TlsUpgrade }
import ldbc.telemetry.*
import ldbc.telemetry.{ DbAttributes, ServerAttributes }
import ldbc.telemetry.{ Span, StatusCode, Tracer }

/**
 * Protocol is a protocol to communicate with MySQL server.
 * It provides a way to authenticate, reset sequence id, and close the connection.
 *
 * Sealed on purpose: [[Protocol.Impl]] is the only implementation, and it wraps whatever
 * [[PacketSocket]] it is given in the transport guard. Keeping the hierarchy closed is what makes
 * "every `Protocol` records transport failures" a property of the type rather than of how callers
 * happen to build one.
 *
 * @tparam F
 *   the effect type
 */
sealed trait Protocol[F[_]] extends UtilityCommands[F], Authentication[F]:

  /**
   * Returns the initial packet.
   *
   * @return
   *   the initial packet
   */
  def initialPacket: InitialPacket

  /**
   * Class that holds MySQL host information.
   *
   * @return
   *   the host information
   */
  def hostInfo: HostInfo

  /**
   * Receive the next `ResponsePacket`, or raise an exception if EOF is reached before a complete
   * message arrives.
   */
  def receive[P <: ResponsePacket](decoder: Decoder[P]): F[P]

  /** Send the specified request packet. */
  def send(request: RequestPacket): F[Unit]

  /**
   * Resets the sequence id.
   */
  def resetSequenceId: F[Unit]

  /**
   * Resets the connection.
   */
  def resetConnection: F[Unit]

  /**
   * Controls whether or not multiple SQL statements are allowed to be executed at once.
   *
   * NOTE: It can only be used for batch processing with Insert, Update, and Delete statements.
   *
   * @param optionOperation
   * [[EnumMySQLSetOption.MYSQL_OPTION_MULTI_STATEMENTS_ON]] or [[EnumMySQLSetOption.MYSQL_OPTION_MULTI_STATEMENTS_OFF]]
   */
  def setOption(optionOperation: EnumMySQLSetOption): F[Unit]

  /**
   * Enables multiple SQL statements to be executed at once.
   *
   * NOTE: It can only be used for batch processing with Insert, Update, and Delete statements.
   */
  def enableMultiQueries: F[Unit] = setOption(EnumMySQLSetOption.MYSQL_OPTION_MULTI_STATEMENTS_ON)

  /**
   * Disables multiple SQL statements to be executed at once.
   *
   * NOTE: It can only be used for batch processing with Insert, Update, and Delete statements.
   */
  def disableMultiQueries: F[Unit] = setOption(EnumMySQLSetOption.MYSQL_OPTION_MULTI_STATEMENTS_OFF)

  /**
   * Repeats the process `times` times.
   *
   * @param times
   *   the number of times to repeat the process
   * @param decoder
   *   the decoder to decode the response packet
   * @tparam P
   *   the type of the response packet
   * @return
   *   a vector of the response packets
   */
  def repeatProcess[P <: ResponsePacket](times: Int, decoder: Decoder[P]): F[Vector[P]]

  /**
   * Whether `CLIENT_DEPRECATE_EOF` was agreed with the server, which decides whether column definitions are followed by
   * an EOF packet and whether a result set ends with one.
   */
  def eofDeprecated: Boolean

  /**
   * Reads `count` column definitions, and the EOF packet that follows them unless `CLIENT_DEPRECATE_EOF` was agreed.
   *
   * Column definitions are followed by an EOF packet whenever the flag was not agreed — after the definitions of a
   * result set, and after the parameter and column definitions of a prepared statement, when there are any. Taking that
   * EOF packet for the end of the rows reports an empty result and leaves the rows to be read as the reply to the next
   * command. MySQL Connector/J skips it on the same condition (`TextResultsetReader`, `ServerPreparedQuery`).
   *
   * @param count the number of column definitions the server announced
   */
  def readColumnDefinitions(count: Int): F[Vector[ColumnDefinitionPacket]]

  /**
   * Reads the column definitions of a binary result set and reports whether rows follow them.
   *
   * When a server-side cursor was opened, the server sends no rows with the result: the packet after the column
   * definitions carries `SERVER_STATUS_CURSOR_EXISTS`, and the rows are fetched later with `COM_STMT_FETCH`. Without
   * `CLIENT_DEPRECATE_EOF` that packet is the EOF that ends the column definitions, so reading on for rows would wait
   * for packets that never come. MySQL Connector/J checks the same flag (`BinaryResultsetReader`).
   *
   * @param count the number of column definitions the server announced
   * @return the column definitions, and whether rows follow them in this response
   */
  def readBinaryResultColumns(count: Int): F[(Vector[ColumnDefinitionPacket], Boolean)]

  /**
   * Reads until EOF is reached.
   *
   * @param decoder
   *   the decoder to decode the response packet
   * @tparam P
   *   the type of the response packet
   * @return
   *   a vector of the response packets
   */
  def readUntilEOF[P <: ResponsePacket](decoder: Decoder[P | EOFPacket | ERRPacket]): F[Vector[P]]

  /**
   * Reads and discards the results the server still has for the last command.
   *
   * A `CALL` of a procedure that returns result sets, or several statements sent at once, is answered with more than
   * one result, and every result but the last carries `SERVER_MORE_RESULTS_EXISTS` in the status flags that end it.
   * A result left unread would be taken by the next command as its own response, and every response after it would be
   * off by one. As in MySQL Connector/J, results are read until the server reports no more; this driver does not yet
   * expose the further results through `getMoreResults`, so they are discarded.
   */
  def skipRemainingResults: F[Unit]

  /**
   * Reads the results the server still has for the last command, so that they can be handed out one by one.
   *
   * As in MySQL Connector/J, every result after the first is kept rather than discarded: a `CALL` of a procedure that
   * returns result sets answers with each of them and then with the OK packet of the call itself, and JDBC hands them
   * out through `getMoreResults` / `getResultSet` / `getUpdateCount`. Results are read until the server reports no
   * more, so the next command still finds the stream at its own reply.
   *
   * @param binary whether rows are in the binary format of a server-side prepared statement rather than in text
   * @return the further results, in the order the server sent them
   */
  def readRemainingResults(binary: Boolean): F[Vector[Protocol.FurtherResult]]

  /**
   * Returns the server variables.
   */
  def serverVariables(): F[Map[String, String]]

  /**
   * Makes the session character set utf8mb4, which is what every statement is encoded in.
   *
   * The collation requested in the handshake is not always the one the server applies, so the session variables read
   * after authentication are checked and, when `character_set_client` or `character_set_connection` is anything else,
   * `SET NAMES utf8mb4` is sent. Returns the variables as they are after that.
   */
  def ensureUtf8mb4Session(serverVariables: Map[String, String]): F[Map[String, String]]

  /**
   * Seeds the tracked `NO_BACKSLASH_ESCAPES` state from the `sql_mode` read after authentication.
   *
   * The state is first taken from the server greeting, which is sent before the server runs `init_connect`, so an
   * `init_connect` that changes the sql_mode would leave it wrong until the next OK packet. The variables read after
   * authentication reflect it, as MySQL Connector/J relies on.
   */
  def adoptSessionSqlMode(serverVariables: Map[String, String]): F[Unit]

  /**
   * Whether the current server session has the `NO_BACKSLASH_ESCAPES` sql_mode enabled.
   *
   * This tracks the live server status: it is seeded from the initial handshake and updated from the
   * status flags of every packet that passes through [[receive]], so a mid-session `SET sql_mode` is
   * reflected. Client-side statement construction consults this to escape string literals correctly.
   *
   * Note that the packet ending a result set does not pass through here: `readUntilEOF` and
   * `repeatProcess` read from the socket directly. What keeps this current is the OK packet of
   * statements that return no result set, which is what a `SET sql_mode` is.
   */
  def noBackslashEscapes: F[Boolean]

  /**
   * Whether the transport underlying this connection has failed — an I/O error, a packet decode
   * failure, or a read/write that was cancelled part-way through.
   *
   * Delegated to the underlying [[PacketSocket]], which is the layer that knows whether a packet was
   * completed. `isClosed` on the owning connection and statement reports it, which is how the pool
   * evicts the session.
   */
  def transportFailed: F[Boolean]

  /**
   * Narrows the packet-size limit to what the server will actually accept.
   *
   * The server's `max_allowed_packet` is not knowable before the session is up — it arrives with the
   * other session variables — so the limit starts at whatever was configured and is tightened here.
   * The smaller of the two always wins: exceeding the server's limit gets the connection closed
   * underneath us with no usable diagnosis, while exceeding the caller's own limit ignores a ceiling
   * they set deliberately. The protocol's own maximum bounds both, since a single packet cannot
   * describe more than three bytes of length.
   *
   * Called once, when the session is established. Resetting a connection does not repeat it: the
   * server restores its session variables to the same global value the limit was taken from, so
   * there is nothing new to learn. A limit changed on the server afterwards is picked up by
   * connections opened from then on, not by ones already in a pool.
   *
   * @param serverVariables the session variables read straight after authentication
   */
  def adoptServerPacketLimit(serverVariables: Map[String, String]): F[Unit]

object Protocol:

  /** The character set every statement is encoded in, and so the only one a session may use. */
  private[ldbc] val UTF8MB4 = "utf8mb4"

  private val SET_NAMES_UTF8MB4 = "SET NAMES utf8mb4"

  /**
   * The collation requested in the handshake: `utf8mb4_0900_ai_ci` (255), or `utf8mb4_general_ci` (45) on a server
   * older than 8.0.1, which does not have the former.
   *
   * As in MySQL Connector/J, the character set the server announces in its greeting is never echoed back. Statements
   * are always sent as UTF-8, so a session in another character set would parse them differently from how they were
   * escaped, and in sjis, gbk or big5 a backslash inserted by escaping can be taken as the second byte of a multibyte
   * character. The greeting is not reliable either, because it carries only the lower byte of the server collation ID.
   */
  private[ldbc] def handshakeCollation(serverVersion: Version): Int =
    if serverVersion.compare(Version(8, 0, 1)) >= 0 then 255 else 45

  /**
   * The packet size limit to use once the server's own limit is known.
   *
   * Two values bound a message and the smaller wins. The server's `max_allowed_packet` is what the
   * peer will actually accept; going past it gets the connection closed from the other end, with
   * nothing on this side to explain why. The configured value is a ceiling its owner chose, and
   * widening it here would ignore that choice.
   *
   * The protocol's own maximum does not appear here. A packet header describes its length in three
   * bytes, but a message past that is carried by several packets, so framing bounds the step size and
   * not the message. Narrowing to it would make a value the server accepts unreachable.
   *
   * A server that does not report the variable, or reports something unusable, leaves the configured
   * value in place rather than guessing.
   */
  private[ldbc] def effectivePacketLimit(configured: Int, serverVariables: Map[String, String]): Int =
    serverVariables.get("max_allowed_packet").flatMap(_.trim.toIntOption).filter(_ > 0) match
      case Some(serverLimit) => Math.min(configured, serverLimit)
      case None              => configured

  private val SELECT_SERVER_VARIABLES_QUERY =
    "SELECT @@session.auto_increment_increment AS auto_increment_increment, @@character_set_client AS character_set_client, @@character_set_connection AS character_set_connection, @@character_set_results AS character_set_results, @@character_set_server AS character_set_server, @@collation_server AS collation_server, @@collation_connection AS collation_connection, @@init_connect AS init_connect, @@interactive_timeout AS interactive_timeout, @@license AS license, @@lower_case_table_names AS lower_case_table_names, @@max_allowed_packet AS max_allowed_packet, @@net_write_timeout AS net_write_timeout, @@performance_schema AS performance_schema, @@sql_mode AS sql_mode, @@system_time_zone AS system_time_zone, @@time_zone AS time_zone, @@transaction_isolation AS transaction_isolation, @@wait_timeout AS wait_timeout"

  /**
   * Decodes the EOF packet that ends column definitions when `CLIENT_DEPRECATE_EOF` was not agreed, failing on anything
   * else rather than consuming a packet that belongs to the rows.
   */
  private def columnsEndDecoder(capabilityFlags: Set[CapabilitiesFlags]): Decoder[EOFPacket] =
    (bits: BitVector) =>
      if (bits.getByte(0) & 0xff) == EOFPacket.STATUS then EOFPacket.decoder(capabilityFlags).decode(bits.drop(8))
      else
        Attempt.failure(
          Err(
            f"Expected the EOF packet that ends column definitions, but the packet starts with 0x${ bits.getByte(0) & 0xff }%02X."
          )
        )

  /** A result the server sent after the first one of a command. */
  enum FurtherResult:

    /** A result set, with the column definitions and rows the server sent. */
    case Rows(columns: Vector[ColumnDefinitionPacket], rows: Vector[ResultSetRowPacket])

    /** An update count, from the OK packet that ended a statement or the call itself. */
    case UpdateCount(affectedRows: Long)

  private[ldbc] case class Impl[F[_]] private[Protocol] (
    initialPacket:               InitialPacket,
    hostInfo:                    HostInfo,
    socket:                      PacketSocket[F],
    useSSL:                      Boolean = false,
    allowPublicKeyRetrieval:     Boolean = false,
    capabilityFlags:             Set[CapabilitiesFlags],
    sequenceIdRef:               Ref[F, Byte],
    maxAllowedPacketRef:         Ref[F, Int],
    defaultAuthenticationPlugin: Option[AuthenticationPlugin[F]],
    plugins:                     Map[String, AuthenticationPlugin[F]]
  )(using tracer: Tracer[F], ex: Exchange[F], F: Concurrent[F])
    extends Protocol[F]:

    /** Shows only which server and user the protocol talks to, through the host information that masks the password. */
    override def toString: String = s"Protocol($hostInfo, serverVersion=${ initialPacket.serverVersion })"

    private val attributes = List(
      DbAttributes.DbSystemName(DbAttributes.DbSystemNameValue.Mysql.value),
      ServerAttributes.ServerAddress(hostInfo.host),
      ServerAttributes.ServerPort(hostInfo.port.toLong),
      MysqlTelemetryAttribute.dbMysqlVersion(initialPacket.serverVersion.toString),
      MysqlTelemetryAttribute.dbMysqlThreadId(initialPacket.threadId)
    ) ++ hostInfo.database
      .map(db => DbAttributes.DbNamespace(db))
      .toList

    private val noBackslashEscapesRef: Ref[F, Boolean] =
      Ref.unsafe[F, Boolean](initialPacket.statusFlags.contains(ServerStatusFlags.SERVER_STATUS_NO_BACKSLASH_ESCAPES))

    override def noBackslashEscapes: F[Boolean] = noBackslashEscapesRef.get

    /** Whether the last result read was followed by another one, from `SERVER_MORE_RESULTS_EXISTS`. */
    private val moreResultsRef: Ref[F, Boolean] = Ref.unsafe[F, Boolean](false)

    private def moreResultsIn(statusFlags: Set[ServerStatusFlags]): F[Unit] =
      moreResultsRef.set(statusFlags.contains(ServerStatusFlags.SERVER_MORE_RESULTS_EXISTS))

    override def skipRemainingResults: F[Unit] = readRemainingResults(binary = false).map(_ => ())

    override def readRemainingResults(binary: Boolean): F[Vector[Protocol.FurtherResult]] =
      val rowDecoder =
        if binary then binaryResultSetRowDecoder(initialPacket.capabilityFlags)
        else textResultSetRowDecoder(initialPacket.capabilityFlags)
      def loop(acc: Vector[Protocol.FurtherResult]): F[Vector[Protocol.FurtherResult]] =
        moreResultsRef.get.flatMap {
          case false => F.pure(acc)
          case true  =>
            receive(ColumnsNumberPacket.decoder(initialPacket.capabilityFlags)).flatMap {
              case ok: OKPacket     => loop(acc :+ Protocol.FurtherResult.UpdateCount(ok.affectedRows))
              case error: ERRPacket =>
                moreResultsRef.set(false) *> F.raiseError(
                  error.toException("Error in a further result of the statement")
                )
              case columns: ColumnsNumberPacket =>
                for
                  definitions <- readColumnDefinitions(columns.size)
                  rows        <- readUntilEOF[ResultSetRowPacket](rowDecoder)
                  results     <- loop(acc :+ Protocol.FurtherResult.Rows(definitions, rows))
                yield results
            }
        }
      loop(Vector.empty)

    override def transportFailed: F[Boolean] = socket.transportFailed

    override def adoptServerPacketLimit(serverVariables: Map[String, String]): F[Unit] =
      maxAllowedPacketRef.update(effectivePacketLimit(_, serverVariables))

    override def receive[P <: ResponsePacket](decoder: Decoder[P]): F[P] =
      F.flatTap(socket.receive(decoder)) {
        case ok: OKPacket =>
          noBackslashEscapesRef.set(ok.statusFlags.contains(ServerStatusFlags.SERVER_STATUS_NO_BACKSLASH_ESCAPES)) *>
            moreResultsIn(ok.statusFlags)
        case eof: EOFPacket =>
          noBackslashEscapesRef.set(eof.statusFlags.contains(ServerStatusFlags.SERVER_STATUS_NO_BACKSLASH_ESCAPES)) *>
            moreResultsIn(eof.statusFlags)
        case _ => F.unit
      }

    override def send(request: RequestPacket): F[Unit] = socket.send(request)

    override def comQuit(): F[Unit] =
      exchange[F, Unit](TelemetrySpanName.CONNECTION_CLOSE) { (span: Span[F]) =>
        span.addAttributes(attributes*) *> socket.send(ComQuitPacket())
      }

    override def comInitDB(schema: String): F[Unit] =
      exchange[F, Unit](TelemetrySpanName.CHANGE_DATABASE) { (span: Span[F]) =>
        span.addAttributes((attributes ++ List(DbAttributes.DbNamespace(schema)))*) *>
          socket.send(ComInitDBPacket(schema)) *>
          socket.receive(GenericResponsePackets.decoder(initialPacket.capabilityFlags)).flatMap {
            case error: ERRPacket =>
              val ex = error.toException(s"Failed to change schema to '$schema'")
              span.recordException(ex, error.attributes*) *>
                span.setStatus(StatusCode.Error, ex.getMessage) *>
                F.raiseError(ex)
            case ok: OKPacket => F.unit
          }
      }

    override def comStatistics(): F[StatisticsPacket] =
      exchange[F, StatisticsPacket](TelemetrySpanName.COMMAND_STATISTICS) { (span: Span[F]) =>
        span.addAttributes(attributes*) *>
          socket.send(ComStatisticsPacket()) *>
          socket.receive(StatisticsPacket.decoder)
      }

    override def comPing(): F[Boolean] = ping(None)

    override def comPing(readTimeout: FiniteDuration): F[Boolean] = ping(Some(readTimeout))

    /**
     * Sends `COM_PING` and reads its answer, within `readTimeout` when one is given.
     *
     * The limit is put on the read itself, inside the exchange, as MySQL Connector/J sets the socket timeout
     * for the ping: the exchange cannot be interrupted from outside. A read cut short leaves the packet
     * half-read, which the packet socket records as a transport failure.
     */
    private def ping(readTimeout: Option[FiniteDuration]): F[Boolean] =
      exchange[F, Boolean](TelemetrySpanName.PING) { (span: Span[F]) =>
        val answer = socket.receive(GenericResponsePackets.decoder(initialPacket.capabilityFlags))
        span.addAttributes(attributes*) *>
          socket.send(ComPingPacket()) *>
          readTimeout
            .fold(answer)(limit =>
              F.timeout(answer, limit)(
                new SQLTimeoutException(s"The server did not answer the ping within $limit.", sqlState = Some("08S01"))
              )
            )
            .flatMap {
              case error: ERRPacket =>
                val ex = error.toException
                span.recordException(ex, error.attributes*) *>
                  span.setStatus(StatusCode.Error, ex.getMessage) *>
                  F.pure(false)
              case ok: OKPacket => F.pure(true)
            }
      }

    override def comResetConnection(): F[Unit] =
      exchange[F, Unit](TelemetrySpanName.CONNECTION_RESET) { (span: Span[F]) =>
        span.addAttributes(attributes*) *>
          socket.send(ComResetConnectionPacket()) *>
          socket.receive(GenericResponsePackets.decoder(initialPacket.capabilityFlags)).flatMap {
            case error: ERRPacket =>
              val ex = error.toException("Failed to execute reset connection")
              span.recordException(ex, error.attributes*) *>
                span.setStatus(StatusCode.Error, ex.getMessage) *>
                F.raiseError(ex)
            case ok: OKPacket => F.unit
          }
      }

    override def withMultiStatements[A](fa: F[A]): F[A] =
      F.uncancelable(
        (resetSequenceId *> comSetOption(EnumMySQLSetOption.MYSQL_OPTION_MULTI_STATEMENTS_ON) *> fa).attempt.flatMap {
          outcome =>
            (resetSequenceId *> comSetOption(EnumMySQLSetOption.MYSQL_OPTION_MULTI_STATEMENTS_OFF)).attempt.flatMap {
              switchedOff =>
                (outcome, switchedOff) match
                  case (Left(error), _)        => F.raiseError(error)
                  case (Right(_), Left(error)) => F.raiseError(error)
                  case (Right(value), _)       => F.pure(value)
            }
        }
      )

    override def comSetOption(optionOperation: EnumMySQLSetOption): F[Unit] =
      exchange[F, Unit](TelemetrySpanName.SET_OPTION_MULTI_STATEMENTS(optionOperation.code)) { (span: Span[F]) =>
        span.addAttributes(attributes*) *>
          socket.send(ComSetOptionPacket(optionOperation)) *>
          socket.receive(GenericResponsePackets.decoder(initialPacket.capabilityFlags)).flatMap {
            case error: ERRPacket =>
              val ex = error.toException("Failed to execute set option")
              span.recordException(ex, error.attributes*) *>
                span.setStatus(StatusCode.Error, ex.getMessage) *>
                F.raiseError(ex)
            case eof: EOFPacket => F.unit
            case ok: OKPacket   => F.unit
          }
      }

    override def resetSequenceId: F[Unit] =
      sequenceIdRef.update(_ => 0.toByte)

    override def resetConnection: F[Unit] = resetSequenceId *> comResetConnection()

    override def setOption(optionOperation: EnumMySQLSetOption): F[Unit] =
      resetSequenceId *> comSetOption(optionOperation)

    override val eofDeprecated: Boolean = capabilityFlags.contains(CapabilitiesFlags.CLIENT_DEPRECATE_EOF)

    override def readColumnDefinitions(count: Int): F[Vector[ColumnDefinitionPacket]] =
      readColumnsAndEnd(count).map(_._1)

    override def readBinaryResultColumns(count: Int): F[(Vector[ColumnDefinitionPacket], Boolean)] =
      readColumnsAndEnd(count).map {
        case (definitions, end) =>
          (definitions, !end.exists(_.statusFlags.contains(ServerStatusFlags.SERVER_STATUS_CURSOR_EXISTS)))
      }

    /** Reads the column definitions, and the EOF packet that ends them unless `CLIENT_DEPRECATE_EOF` was agreed. */
    private def readColumnsAndEnd(count: Int): F[(Vector[ColumnDefinitionPacket], Option[EOFPacket])] =
      repeatProcess(count, ColumnDefinitionPacket.decoder(initialPacket.capabilityFlags)).flatMap { definitions =>
        if count > 0 && !eofDeprecated then
          socket.receive(Protocol.columnsEndDecoder(initialPacket.capabilityFlags)).map(end => (definitions, Some(end)))
        else F.pure((definitions, None))
      }

    override def repeatProcess[P <: ResponsePacket](times: Int, decoder: Decoder[P]): F[Vector[P]] =
      val builder = Vector.newBuilder[P]

      def read(remaining: Int): F[Vector[P]] =
        if remaining <= 0 then F.pure(builder.result())
        else
          socket.receive(decoder).flatMap { result =>
            builder += result
            read(remaining - 1)
          }

      read(times)

    override def readUntilEOF[P <: ResponsePacket](decoder: Decoder[P | EOFPacket | ERRPacket]): F[Vector[P]] =
      val builder = Vector.newBuilder[P]
      def loop: F[Vector[P]] =
        socket.receive(decoder).flatMap {
          case eof: EOFPacket   => moreResultsIn(eof.statusFlags).as(builder.result())
          case error: ERRPacket =>
            moreResultsRef.set(false) *> F.raiseError(error.toException("Error during database operation"))
          case row =>
            builder += row.asInstanceOf[P]
            loop
        }

      loop

    override def adoptSessionSqlMode(serverVariables: Map[String, String]): F[Unit] =
      serverVariables.get("sql_mode") match
        case Some(sqlMode) => noBackslashEscapesRef.set(sqlMode.contains("NO_BACKSLASH_ESCAPES"))
        case None          => F.unit

    override def ensureUtf8mb4Session(serverVariables: Map[String, String]): F[Map[String, String]] =
      val charsetVariables = List("character_set_client", "character_set_connection")
      if charsetVariables.forall(name => serverVariables.get(name).exists(_.equalsIgnoreCase(Protocol.UTF8MB4))) then
        F.pure(serverVariables)
      else
        resetSequenceId *>
          send(ComQueryPacket(Protocol.SET_NAMES_UTF8MB4, initialPacket.capabilityFlags, ListMap.empty)) *>
          receive(GenericResponsePackets.decoder(initialPacket.capabilityFlags)).flatMap {
            case error: ERRPacket => F.raiseError(error.toException(Some(Protocol.SET_NAMES_UTF8MB4), None))
            case _                =>
              F.pure(
                serverVariables ++ List(
                  "character_set_client"     -> Protocol.UTF8MB4,
                  "character_set_connection" -> Protocol.UTF8MB4,
                  "character_set_results"    -> Protocol.UTF8MB4
                )
              )
          }

    override def serverVariables(): F[Map[String, String]] =
      resetSequenceId *>
        send(ComQueryPacket(SELECT_SERVER_VARIABLES_QUERY, initialPacket.capabilityFlags, ListMap.empty)) *>
        receive(ColumnsNumberPacket.decoder(initialPacket.capabilityFlags)).flatMap {
          case _: OKPacket      => F.pure(Map.empty)
          case error: ERRPacket =>
            F.raiseError(error.toException(Some(SELECT_SERVER_VARIABLES_QUERY), None))
          case result: ColumnsNumberPacket =>
            for
              columnDefinitions <-
                readColumnDefinitions(result.size)
              resultSetRow <- readUntilEOF[ResultSetRowPacket](
                                textResultSetRowDecoder(initialPacket.capabilityFlags)
                              )
            yield columnDefinitions.zipWithIndex.flatMap {
              case (col, i) =>
                resultSetRow.headOption.map { row =>
                  val fieldBytes = TextColumnValueDecoder.extractColumn(row.rawBytes, i, Vector.empty)
                  col.name -> fieldBytes.map(b => new String(b, col.charset)).getOrElse("")
                }
            }.toMap
        }

    /**
     * Read until the authentication is OK.
     * If an error is returned from the server, it throws an exception and exits.
     *
     * @param plugin
     * Authentication plugin
     */
    private def readUntilOk(
      plugin:       AuthenticationPlugin[F],
      password:     String,
      span:         Span[F],
      scrambleBuff: Option[Array[Byte]] = None
    ): F[Unit] =
      socket.receive(AuthenticationPacket.decoder(initialPacket.capabilityFlags)).flatMap {
        case more: AuthMoreDataPacket
          if (allowPublicKeyRetrieval || useSSL) && more.authenticationMethodData
            .mkString("") == Authentication.FULL_AUTH =>
          plugin match
            case plugin: (CachingSha2PasswordPlugin[F] @unchecked) =>
              cachingSha2Authentication(
                plugin,
                password,
                scrambleBuff.getOrElse(initialPacket.scrambleBuff)
              ) *> readUntilOk(
                plugin,
                password,
                span
              )
            case plugin: (Sha256PasswordPlugin[F] @unchecked) =>
              sha256Authentication(
                plugin,
                password,
                scrambleBuff.getOrElse(initialPacket.scrambleBuff)
              ) *> readUntilOk(plugin, password, span)
            case unknown =>
              F.raiseError(
                new SQLInvalidAuthorizationSpecException(
                  s"Unexpected authentication method: $unknown",
                  detail = Some(
                    "This error may be due to lack of support on the ldbc side or a newly added plugin on the MySQL side."
                  ),
                  hint = Some(
                    "Report Issues here: https://github.com/takapi327/ldbc/issues/new?assignees=&labels=&projects=&template=feature_request.md&title="
                  )
                )
              )
        case more: AuthMoreDataPacket if more.authenticationMethodData.mkString("") == Authentication.FULL_AUTH =>
          F.raiseError(
            new SQLInvalidAuthorizationSpecException(
              "Public Key Retrieval is not allowed",
              detail = Some(
                "The server requested full authentication, which needs either an SSL connection or the server's RSA public key to send the password."
              ),
              hint = Some("Enable SSL, or set allowPublicKeyRetrieval to true.")
            )
          )
        case more: AuthMoreDataPacket        => readUntilOk(plugin, password, span)
        case packet: AuthSwitchRequestPacket => changeAuthenticationMethod(packet, password, span)
        case ok: OKPacket                    =>
          noBackslashEscapesRef.set(ok.statusFlags.contains(ServerStatusFlags.SERVER_STATUS_NO_BACKSLASH_ESCAPES))
        case error: ERRPacket =>
          F.raiseError(
            error.toException(
              s"Check that the ${ hostInfo.host }:${ hostInfo.port } server is running or that the authentication information, etc. used for the connection is correct."
            )
          )
        case unknown: UnknownPacket => F.raiseError(unknown.toException("Error during database operation"))
        case unknown                =>
          F.raiseError(
            new SQLInvalidAuthorizationSpecException(
              "Unexpected packets processed",
              detail = Some(
                "This error may be due to a lack of support on the ldbc side or a change in behaviour on the MySQL side."
              ),
              hint = Some(
                "Report Issues here: https://github.com/takapi327/ldbc/issues/new?assignees=&labels=&projects=&template=bug_report.md&title="
              )
            )
          )
      }

    /**
     * If authentication method mismatch happens,
     * server sends to client the Protocol::AuthSwitchRequest: which contains the name of the client authentication method to be used and the first authentication payload generated by the new method.
     * Client should switch to the requested authentication method and continue the exchange as dictated by that method.
     *
     * @param switchRequestPacket
     * Authentication method Switch Request Packet
     */
    private def changeAuthenticationMethod(
      switchRequestPacket: AuthSwitchRequestPacket,
      password:            String,
      span:                Span[F]
    ): F[Unit] =
      resolveAuthPlugin(switchRequestPacket.pluginName, span).flatMap {
        case plugin: (CachingSha2PasswordPlugin[F] @unchecked) =>
          for
            hashedPassword <- plugin.hashPassword(password, switchRequestPacket.pluginProvidedData)
            _              <- socket.send(AuthSwitchResponsePacket(hashedPassword))
            _              <- readUntilOk(
                   plugin,
                   password,
                   span,
                   Some(switchRequestPacket.pluginProvidedData)
                 )
          yield ()
        case plugin: (Sha256PasswordPlugin[F] @unchecked) =>
          sha256Authentication(plugin, password, switchRequestPacket.pluginProvidedData) *> readUntilOk(
            plugin,
            password,
            span
          )
        case plugin =>
          for
            hashedPassword <- plugin.hashPassword(password, switchRequestPacket.pluginProvidedData)
            _              <- socket.send(AuthSwitchResponsePacket(hashedPassword))
            _              <- readUntilOk(
                   plugin,
                   password,
                   span,
                   Some(switchRequestPacket.pluginProvidedData)
                 )
          yield ()
      }

    /**
     * Plain text handshake
     *
     * @param plugin
     * Authentication plugin
     * @param scrambleBuff
     * Scramble buffer for authentication payload
     */
    private def plainTextHandshake(
      plugin:       AuthenticationPlugin[F],
      password:     String,
      scrambleBuff: Array[Byte]
    ): F[Unit] =
      plugin
        .hashPassword(password, scrambleBuff)
        .flatMap(hashedPassword => socket.send(AuthSwitchResponsePacket(hashedPassword)))

    /**
     * SSL handshake.
     * Send a plain password to use SSL/TLS encrypted secure communication.
     */
    private def sslHandshake(password: String): F[Unit] =
      socket.send(AuthSwitchResponsePacket.unsafeFromBytes((password + "\u0000").getBytes(StandardCharsets.UTF_8)))

    /**
     * Allow public key retrieval request.
     * RSA-encrypted communication, where the public key is used to encrypt the password for communication.
     *
     * @param plugin
     * Authentication plugin
     * @param scrambleBuff
     * Scramble buffer for authentication payload
     */
    private def allowPublicKeyRetrievalRequest(
      plugin:       EncryptPasswordPlugin,
      password:     String,
      scrambleBuff: Array[Byte]
    ): F[Unit] =
      socket.receive(AuthMoreDataPacket.decoder).flatMap { moreData =>
        val publicKeyString = moreData.authenticationMethodData.iterator
          .map("%02x" format _)
          .map(hex => Integer.parseInt(hex, 16).toChar)
          .mkString("")
        val encryptPassword =
          plugin.encryptPassword(password, scrambleBuff, publicKeyString)
        socket.send(AuthSwitchResponsePacket.unsafeFromBytes(encryptPassword))
      }

    /**
     * SHA-256 authentication
     *
     * @param plugin
     * Authentication plugin
     * @param scrambleBuff
     * Scramble buffer for authentication payload
     */
    private def sha256Authentication(
      plugin:       Sha256PasswordPlugin[F],
      password:     String,
      scrambleBuff: Array[Byte]
    ): F[Unit] =
      (useSSL, allowPublicKeyRetrieval) match
        case (true, _)     => sslHandshake(password)
        case (false, true) =>
          socket
            .send(AuthPublicKeyRequestPacket.Sha256) *> allowPublicKeyRetrievalRequest(plugin, password, scrambleBuff)
        case (_, _) => plainTextHandshake(plugin, password, scrambleBuff)

    /**
     * Caching SHA-2 authentication
     *
     * @param plugin
     * Authentication plugin
     * @param scrambleBuff
     * Scramble buffer for authentication payload
     */
    private def cachingSha2Authentication(
      plugin:       CachingSha2PasswordPlugin[F],
      password:     String,
      scrambleBuff: Array[Byte]
    ): F[Unit] =
      (useSSL, allowPublicKeyRetrieval) match
        case (true, _)     => sslHandshake(password)
        case (false, true) =>
          socket.send(AuthPublicKeyRequestPacket.CachingSha2) *> allowPublicKeyRetrievalRequest(
            plugin,
            password,
            scrambleBuff
          )
        case (_, _) => plainTextHandshake(plugin, password, scrambleBuff)

    /**
     * Handshake with the server.
     *
     * @param plugin
     * Authentication plugin
     */
    private def handshake(plugin: AuthenticationPlugin[F], username: String, password: String): F[Unit] =
      for
        hashedPassword <- plugin.hashPassword(password, initialPacket.scrambleBuff)
        handshakeResponse = HandshakeResponsePacket(
                              capabilityFlags,
                              username,
                              hashedPassword.length.toByte +: hashedPassword.toArray,
                              plugin.name.toString,
                              Protocol.handshakeCollation(initialPacket.serverVersion),
                              hostInfo.database
                            )
        _ <- socket.send(handshakeResponse)
      yield ()

    override def startAuthentication(username: String, password: String): F[Unit] =
      exchange[F, Unit](TelemetrySpanName.CONNECTION_CREATE) { (span: Span[F]) =>
        val resolvedPlugin: F[AuthenticationPlugin[F]] =
          defaultAuthenticationPlugin match
            case Some(plugin) => checkRequiresConfidentiality(plugin, span).as(plugin)
            case None         => resolveAuthPlugin(initialPacket.authPlugin, span)
        span.addAttributes(
          (attributes ++ List(
            MysqlTelemetryAttribute.dbMysqlAuthPlugin(initialPacket.authPlugin),
            Attribute("username", username)
          ))*
        ) *> resolvedPlugin.flatMap(plugin =>
          handshake(plugin, username, password) *> readUntilOk(plugin, password, span)
        )
      }

    override def changeUser(user: String, password: String): F[Unit] =
      exchange[F, Unit](TelemetrySpanName.CHANGE_USER) { (span: Span[F]) =>
        span.addAttributes(attributes*) *> resolveAuthPlugin(initialPacket.authPlugin, span).flatMap(plugin =>
          for
            hashedPassword <- plugin.hashPassword(password, initialPacket.scrambleBuff)
            _              <- socket.send(
                   ComChangeUserPacket(
                     capabilityFlags,
                     user,
                     hostInfo.database,
                     Protocol.handshakeCollation(initialPacket.serverVersion),
                     initialPacket.authPlugin,
                     hashedPassword
                   )
                 )
            _ <- readUntilOk(plugin, password, span)
          yield ()
        )
      }

    /**
     * Resolves the authentication plugin the server asked for by name and immediately enforces the
     * confidentiality guard, before any authentication response is generated. This runs on every
     * plugin (re)selection — initial handshake, Change User, and a server-driven AuthSwitchRequest —
     * so a plugin that transmits credentials in cleartext can never be used over a non-SSL
     * connection. Fails closed (sends ComQuit, then raises) on an unknown plugin.
     */
    private def resolveAuthPlugin(pluginName: String, span: Span[F]): F[AuthenticationPlugin[F]] =
      determinatePlugin(pluginName) match
        case Left(error) =>
          span.recordException(error) *>
            span.setStatus(StatusCode.Error, error.getMessage) *>
            socket.send(ComQuitPacket()) *>
            F.raiseError(error)
        case Right(plugin) =>
          checkRequiresConfidentiality(plugin, span).as(plugin)

    private def checkRequiresConfidentiality(plugin: AuthenticationPlugin[F], span: Span[F]): F[Unit] =
      if plugin.requiresConfidentiality && !useSSL then
        val error = new SQLInvalidAuthorizationSpecException(
          s"SSL connection required for plugin '${ plugin.name }'. Check if 'ssl' is enabled.",
          hint = Some(
            """// You can enable SSL. Use SSL.System to verify the server certificate;
              |// SSL.Trusted (trust-all) is for development / self-signed certificates only.
              |           MySQLDataSource.build[IO](....).setSSL(SSL.System)
              |""".stripMargin
          )
        )
        span.recordException(error) *>
          span.setStatus(StatusCode.Error, error.getMessage) *>
          F.raiseError(error)
      else F.unit

    private def determinatePlugin(pluginName: String): Either[ldbc.sql.SQLException, AuthenticationPlugin[F]] =
      plugins
        .get(pluginName)
        .toRight(
          new SQLInvalidAuthorizationSpecException(
            s"Unknown authentication plugin: $pluginName",
            detail = Some(
              "This error may be due to lack of support on the ldbc side or a newly added plugin on the MySQL side."
            ),
            hint = Some(
              "Report Issues here: https://github.com/takapi327/ldbc/issues/new?assignees=&labels=&projects=&template=feature_request.md&title="
            )
          )
        )

  private[ldbc] def apply[F[_]](
    sockets:                     Resource[F, Socket[F]],
    hostInfo:                    HostInfo,
    debug:                       Boolean,
    sslOptions:                  Option[SSLNegotiation.Options[F]],
    allowPublicKeyRetrieval:     Boolean = false,
    readTimeout:                 Duration,
    capabilitiesFlags:           Set[CapabilitiesFlags],
    maxAllowedPacketRef:         Ref[F, Int],
    defaultAuthenticationPlugin: Option[AuthenticationPlugin[F]],
    plugins:                     Map[String, AuthenticationPlugin[F]],
    loginDeadline:               LoginDeadline[F]
  )(using Tracer[F], Exchange[F], Concurrent[F], TlsUpgrade[F]): Resource[F, Protocol[F]] =
    for
      sequenceIdRef      <- Resource.eval(Ref.of[F, Byte](0x01))
      initialPacketRef   <- Resource.eval(Ref.of[F, Option[InitialPacket]](None))
      transportFailedRef <- Resource.eval(Ref.of[F, Boolean](false))
      packetSocket       <-
        PacketSocket(
          debug,
          sockets,
          sslOptions,
          sequenceIdRef,
          initialPacketRef,
          readTimeout,
          capabilitiesFlags,
          maxAllowedPacketRef,
          transportFailedRef,
          loginDeadline
        )
      protocol <- Resource.eval(
                    fromPacketSocket(
                      packetSocket,
                      hostInfo,
                      sslOptions,
                      allowPublicKeyRetrieval,
                      capabilitiesFlags,
                      sequenceIdRef,
                      initialPacketRef,
                      maxAllowedPacketRef,
                      defaultAuthenticationPlugin,
                      plugins
                    )
                  )
    yield protocol

  private[ldbc] def fromPacketSocket[F[_]](
    packetSocket:                PacketSocket[F],
    hostInfo:                    HostInfo,
    sslOptions:                  Option[SSLNegotiation.Options[F]],
    allowPublicKeyRetrieval:     Boolean = false,
    capabilitiesFlags:           Set[CapabilitiesFlags],
    sequenceIdRef:               Ref[F, Byte],
    initialPacketRef:            Ref[F, Option[InitialPacket]],
    maxAllowedPacketRef:         Ref[F, Int],
    defaultAuthenticationPlugin: Option[AuthenticationPlugin[F]],
    plugins:                     Map[String, AuthenticationPlugin[F]]
  )(using tracer: Tracer[F], ex: Exchange[F], F: Concurrent[F]): F[Protocol[F]] =
    initialPacketRef.get.flatMap {
      case Some(initialPacket) =>
        F.pure(
          Impl(
            initialPacket,
            hostInfo,
            packetSocket,
            sslOptions.isDefined,
            allowPublicKeyRetrieval,
            CapabilitiesFlags.negotiate(capabilitiesFlags, initialPacket.capabilityFlags),
            sequenceIdRef,
            maxAllowedPacketRef,
            defaultAuthenticationPlugin,
            Map(
              MYSQL_NATIVE_PASSWORD.toString -> MysqlNativePasswordPlugin[F],
              SHA256_PASSWORD.toString       -> Sha256PasswordPlugin[F],
              CACHING_SHA2_PASSWORD.toString -> CachingSha2PasswordPlugin[F](initialPacket.serverVersion)
            ) ++ plugins
          )
        )
      case None =>
        F.raiseError(
          new SQLException(
            "Initial packet is not set",
            detail = Some(
              "This error may be due to a lack of support on the ldbc side or a change in behaviour on the MySQL side."
            ),
            hint = Some(
              "Report Issues here: https://github.com/takapi327/ldbc/issues/new?assignees=&labels=&projects=&template=bug_report.md&title="
            )
          )
        )
    }
