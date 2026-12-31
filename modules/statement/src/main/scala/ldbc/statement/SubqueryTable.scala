/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.statement

import ldbc.dsl.Parameter
import ldbc.dsl.codec.{ Decoder, Encoder }

import ldbc.free.ResultSetIO

/**
 * A query whose rows are a named tuple, used as a table: `FROM (SELECT ...) AS alias`.
 *
 * Its columns are the names of the named tuple, accessed through `Selectable` fields, so a subquery
 * built with [[Query.asTable]] can be joined, filtered and selected like any other table.
 *
 * @tparam N the names of the named tuple
 * @tparam V the types of the values of the named tuple
 */
final class SubqueryTable[N <: Tuple, V <: Tuple] private[ldbc] (
  alias:                 String,
  private[ldbc] val all: List[Column[?]],
  names:                 List[String]
) extends AbstractTable[NamedTuple.NamedTuple[N, V]],
          Selectable:

  @annotation.nowarn("id=E230")
  override def $name: String = alias

  override def statement: String = alias

  override def * : Column[NamedTuple.NamedTuple[N, V]] = SubqueryTable.row(all)

  /** Each name of the named tuple, as its column. */
  type Fields = NamedTuple.Map[NamedTuple.NamedTuple[N, V], Column]

  /** The column of the name `name`, which the type checker has already checked against [[Fields]]. */
  def selectDynamic(name: String): Column[?] = all(names.indexOf(name))

object SubqueryTable:

  /** A type function that drops one `Option` from an optional type, so that a column is optional only once. */
  type Flatten[T] = T match
    case Option[t] => t
    case _         => T

  /**
   * A subquery on the optional side of a join, whose columns are optional since the row may be
   * missing. A column that is already optional stays a single `Option`.
   */
  final class Opt[N <: Tuple, V <: Tuple] private[ldbc] (
    alias:                 String,
    private[ldbc] val all: List[Column[?]],
    names:                 List[String]
  ) extends AbstractTable.Opt[NamedTuple.NamedTuple[N, V]],
            Selectable:

    @annotation.nowarn("id=E230")
    override def $name: String = alias

    override def statement: String = alias

    override def * : Column[Option[NamedTuple.NamedTuple[N, V]]] = SubqueryTable.row[NamedTuple.NamedTuple[N, V]](all).opt

    /** Each name of the named tuple, as its column made optional. */
    type Fields = NamedTuple.Map[NamedTuple.NamedTuple[N, V], Opt.Column]

    /** The column of the name `name`, made optional. */
    def selectDynamic(name: String): ldbc.statement.Column[?] =
      all(names.indexOf(name)).asInstanceOf[ldbc.statement.Column[Any]].opt

  object Opt:

    /** The column of a value of type `A` on the optional side of a join. */
    type Column[A] = ldbc.statement.Column[Option[Flatten[A]]]

  private[ldbc] final case class Query[A, O](
    table:    A,
    column:   Column[TableQuery.Extract[A]],
    name:     String,
    params:   List[Parameter.Dynamic],
    optional: () => TableQuery[A, O]
  ) extends TableQuery[A, O]:
    override private[ldbc] def toOption: TableQuery[A, O] = optional()

  /**
   * Builds the table of the subquery `statement`, whose named tuple has the names `names` and the
   * columns `elements`, one per name.
   */
  private[ldbc] def apply[N <: Tuple, V <: Tuple](
    alias:     String,
    statement: String,
    params:    List[Parameter.Dynamic],
    names:     List[String],
    elements:  List[Column[?]]
  ): TableQuery[SubqueryTable[N, V], Opt[N, V]] =
    if elements.length != names.length then
      throw new IllegalArgumentException(
        s"asTable needs every element of the named tuple to be a single column, but (${ names.mkString(", ") }) selects ${ elements.length } columns."
      )
    val columns = names.zip(elements).map { (name, element) =>
      Column.Impl[Any](
        s"`$name`",
        Some(s"$alias.`$name`"),
        element.decoder.asInstanceOf[Decoder[Any]],
        element.encoder.asInstanceOf[Encoder[Any]]
      )
    }
    val from  = s"($statement) AS $alias"
    val table = new SubqueryTable[N, V](alias, columns, names)
    val opt   = new Opt[N, V](alias, columns, names)
    Query[SubqueryTable[N, V], Opt[N, V]](
      table,
      table.*,
      from,
      params,
      () =>
        Query[Opt[N, V], Opt[N, V]](opt, opt.*, from, params, () => sys.error("unreachable"))
          .asInstanceOf[TableQuery[SubqueryTable[N, V], Opt[N, V]]]
    )

  /** A column that reads every column of `columns` in turn, into a tuple. */
  private[ldbc] def row[T](columns: List[Column[?]]): Column[T] =
    val decoders = columns.map(_.decoder)
    val encoders = columns.map(_.encoder.asInstanceOf[Encoder[Any]])
    new Column[T]:
      override def name:             String                  = columns.map(_.name).mkString(", ")
      override def alias:            Option[String]          = Some(columns.map(c => c.alias.getOrElse(c.name)).mkString(", "))
      override def parameters:       List[Parameter.Dynamic] = Nil
      override def as(name: String): Column[T]               = this
      override def decoder:          Decoder[T]              = sequence(decoders).map(values => Tuple.fromArray(values.toArray).asInstanceOf[T])
      override def encoder:          Encoder[T]              = (value: T) =>
        value.asInstanceOf[Product].productIterator.toList.zip(encoders).map((v, e) => e.encode(v)).reduce(_.product(_))
      override def values:                      Int             = columns.length
      override def updateStatement:             String          = columns.map(c => s"${ c.name } = ?").mkString(", ")
      override def duplicateKeyUpdateStatement: String          =
        columns.map(c => s"${ c.name } = VALUES(${ c.alias.getOrElse(c.name) })").mkString(", ")
      override private[ldbc] def list:          List[Column[?]] = columns
      override def opt: Column[Option[T]] =
        val self = this
        Column.Impl[Option[T]](
          self.name,
          self.alias,
          sequence(columns.map(_.opt.decoder)).map { values =>
            if values.contains(None) then None
            else Some(Tuple.fromArray(values.map(_.asInstanceOf[Option[Any]].get).toArray).asInstanceOf[T])
          },
          {
            case Some(value) => self.encoder.encode(value)
            case None        => columns.map(_ => Encoder.Encoded.success(List(None))).reduce(_.product(_))
          },
          Some(values),
          Some(updateStatement)
        )

  private def sequence(decoders: List[Decoder[?]]): Decoder[List[Any]] = new Decoder[List[Any]]:
    override def offset: Int = decoders.map(_.offset).sum
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, List[Any]]] =
      def loop(rest: List[Decoder[?]], at: Int, acc: List[Any]): ResultSetIO[Either[Decoder.Error, List[Any]]] =
        rest match
          case Nil             => ResultSetIO.pure(Right(acc.reverse))
          case decoder :: tail =>
            decoder.decode(at, statement).flatMap {
              case Left(error)  => ResultSetIO.pure(Left(error))
              case Right(value) => loop(tail, at + decoder.offset, value :: acc)
            }
      loop(decoders, index, Nil)
