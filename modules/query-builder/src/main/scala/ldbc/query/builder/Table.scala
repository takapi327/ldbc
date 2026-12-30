/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.query.builder

import scala.quoted.*

import ldbc.dsl.codec.*

import ldbc.statement.{ AbstractTable, Column }
import ldbc.statement.formatter.Naming

import ldbc.query.builder.interpreter.*
import ldbc.query.builder.Column as ColumnAnnotation

/**
 * A table whose columns are accessed by the names of the fields of its model.
 *
 * It is a `Selectable` whose `Fields` give each field of the model its column, so `city.name` is
 * typed as the column of the `name` field, a name the model does not have is a compile error, and
 * IDEs complete the names.
 */
trait SharedTable extends Selectable:

  type Self

  def columns: List[Column[?]]

  /** The names of the fields of the model, in the same order as [[columns]]. */
  private[ldbc] def fieldNames: List[String]

trait Table[P] extends SharedTable, AbstractTable[P]:

  override type Self = Table[P]

  /** Each field of the model, as its column. */
  type Fields = NamedTuple.Map[NamedTuple.From[P], Column]

  /** The column of the field `name`, which the type checker has already checked against [[Fields]]. */
  def selectDynamic(name: String): Column[?] = columns(fieldNames.indexOf(name))

object Table:

  private[ldbc] case class Impl[P <: Product](
    @annotation.nowarn("id=E230") $name: String,
    columns:                             List[Column[?]],
    fieldNames:                          List[String]
  )(using codec: Codec[P])
    extends Table[P]:

    override def statement: String = $name

    override def * : Column[P] =
      val alias = columns.flatMap(_.alias).mkString(", ")
      Column.Impl[P](
        columns.map(_.name).mkString(", "),
        if alias.isEmpty then None else Some(alias),
        codec.asDecoder,
        codec.asEncoder,
        Some(columns.length),
        Some(columns.map(column => s"${ column.name } = ?").mkString(", "))
      )

  inline def derived[P <: Product]:               Table[P] = ${ derivedImpl[P] }
  inline def derived[P <: Product](name: String): Table[P] = ${ derivedWithNameImpl[P]('name) }

  private def derivedImpl[P <: Product](using
    quotes: Quotes,
    tpe:    Type[P]
  ): Expr[Table[P]] =

    import quotes.reflect.*

    val symbol = TypeRepr.of[P].typeSymbol

    val annot = TypeRepr.of[ColumnAnnotation].typeSymbol

    val naming = Expr.summon[Naming] match
      case Some(naming) => naming
      case None         => '{ Naming.SNAKE }

    val codec = Expr.summon[Codec[P]].getOrElse {
      report.errorAndAbort(s"Codec for type $tpe not found")
    }

    val labels = symbol.primaryConstructor.paramSymss.flatten
      .collect {
        case sym if sym.hasAnnotation(annot) =>
          val annotExpr = sym.getAnnotation(annot).get.asExprOf[ColumnAnnotation]
          '{ $annotExpr.name }
        case sym =>
          val name = Expr(sym.name)
          '{ $naming.format($name) }
      }

    val codecs = Expr.ofSeq(
      symbol.caseFields
        .map { field =>
          field.tree match
            case ValDef(name, tpt, _) =>
              tpt.tpe.asType match
                case '[tpe] =>
                  Expr.summon[Codec[tpe]].getOrElse {
                    report.errorAndAbort(s"Codec for type $tpe not found")
                  }
                case _ =>
                  report.errorAndAbort(s"Type $tpt is not a type")
        }
    )

    val name = Expr(symbol.name)

    val columns = '{
      ${ Expr.ofSeq(labels) }
        .zip($codecs)
        .map {
          case (label: String, codec: Codec[t]) =>
            Column[t](label, $naming.format($name))(using codec.asDecoder, codec.asEncoder)
        }
        .toList
    }

    val fieldNames = Expr(symbol.caseFields.map(_.name))

    '{
      Impl[P](
        $naming.format($name),
        $columns,
        $fieldNames
      )(using $codec)
    }

  private def derivedWithNameImpl[P <: Product](name: Expr[String])(using
    quotes: Quotes,
    tpe:    Type[P]
  ): Expr[Table[P]] =

    import quotes.reflect.*

    val symbol = TypeRepr.of[P].typeSymbol

    val annot = TypeRepr.of[ColumnAnnotation].typeSymbol

    val naming = Expr.summon[Naming] match
      case Some(naming) => naming
      case None         => '{ Naming.SNAKE }

    val codec = Expr.summon[Codec[P]].getOrElse {
      report.errorAndAbort(s"Codec for type $tpe not found")
    }

    val labels = symbol.primaryConstructor.paramSymss.flatten
      .collect {
        case sym if sym.hasAnnotation(annot) =>
          val annotExpr = sym.getAnnotation(annot).get.asExprOf[ColumnAnnotation]
          '{ $annotExpr.name }
        case sym =>
          val name = Expr(sym.name)
          '{ $naming.format($name) }
      }

    val codecs = Expr.ofSeq(
      symbol.caseFields
        .map { field =>
          field.tree match
            case ValDef(name, tpt, _) =>
              tpt.tpe.asType match
                case '[tpe] =>
                  Expr.summon[Codec[tpe]].getOrElse {
                    report.errorAndAbort(s"Codec for type $tpe not found")
                  }
                case _ =>
                  report.errorAndAbort(s"Type $tpt is not a type")
        }
    )

    val columns = '{
      ${ Expr.ofSeq(labels) }
        .zip($codecs)
        .map {
          case (label: String, codec: Codec[t]) =>
            Column[t](label, $name)(using codec.asDecoder, codec.asEncoder)
        }
        .toList
    }

    val fieldNames = Expr(symbol.caseFields.map(_.name))

    '{
      Impl[P](
        $name,
        $columns,
        $fieldNames
      )(using $codec)
    }

  trait Opt[P] extends SharedTable, AbstractTable.Opt[P]:

    override type Self = Opt[P]

    /** Each field of the model, as its column made optional, since the row may be missing. */
    type Fields = NamedTuple.Map[NamedTuple.From[P], Opt.Column]

    /** The column of the field `name`, made optional. */
    def selectDynamic(name: String): ldbc.statement.Column[?] =
      columns(fieldNames.indexOf(name)).asInstanceOf[ldbc.statement.Column[Any]].opt

  object Opt:

    /** The column of a field of type `T` on the optional side of a join; an optional field stays a single `Option`. */
    type Column[T] = ldbc.statement.Column[Option[ExtractOption[T]]]

    private[ldbc] case class Impl[P](
      @annotation.nowarn("id=E230") $name: String,
      columns:                             List[ldbc.statement.Column[?]],
      fieldNames:                          List[String],
      *                                  : ldbc.statement.Column[Option[P]]
    ) extends Opt[P]:

      override def statement: String = $name
