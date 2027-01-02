/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.statement

import scala.annotation.targetName

import cats.data.NonEmptyList
import cats.InvariantSemigroupal

import org.typelevel.twiddles.TwiddleSyntax

import ldbc.dsl.*
import ldbc.dsl.codec.*

import ldbc.statement.Expression.*

import ldbc.free.ResultSetIO

/**
 * Trait for representing SQL Column
 *
 * @tparam A
 *   Scala types that match SQL DataType
 */
trait Column[A]:
  self =>

  /** Column Field Name */
  def name: String

  /** Column alias name */
  def alias: Option[String]

  /**
   * Values bound to the `?` placeholders inside [[name]], in the order they appear.
   *
   * A plain column has none. A function column, such as `STR_TO_DATE(?, ?)`, carries the values of its arguments so
   * that they are bound by the PreparedStatement instead of being written into the SQL text. Every statement that
   * embeds [[name]] or [[alias]] must also bind these values at the same position.
   */
  def parameters: List[Parameter.Dynamic] = List.empty

  /** Functions for setting aliases on columns */
  def as(name: String): Column[A]

  /** Function to get a value of type T from a ResultSet */
  def decoder: Decoder[A]

  /** Function to set a value of type T to a PreparedStatement */
  def encoder: Encoder[A]

  /** Indicator of how many columns are specified */
  def values: Int = 1

  /** Used in select statement `Column, Column` used in the Insert statement */
  def statement: String = name

  /** Used in Insert statement `(Column, Column) VALUES (?,?)` used in the Insert statement */
  def insertStatement: String = s"($name) VALUES (${ List.fill(values)("?").mkString(",") })"

  /** Used in Update statement `Column = ?, Column = ?` used in the Update statement */
  def updateStatement: String

  /** Used in Update statement `Column = VALUES(Column), Column = VALUES(Column)` used in the Duplicate Key Update statement */
  def duplicateKeyUpdateStatement: String

  def opt: Column[Option[A]] = Column.Opt[A](name, alias, decoder, encoder, parameters)

  def count(using Codec[Int]): Column.Count = Column.Count(name, alias, parameters)

  def asc:  OrderBy.Order[A] = OrderBy.Order.asc(this)
  def desc: OrderBy.Order[A] = OrderBy.Order.desc(this)

  private lazy val noBagQuotLabel: String = alias.getOrElse(name)

  private[ldbc] def list: List[Column[?]] = List(this)

  def imap[B](f: A => B)(g: B => A): Column[B] =
    new Column[B]:
      override def name:                        String                  = self.name
      override def alias:                       Option[String]          = self.alias
      override def parameters:                  List[Parameter.Dynamic] = self.parameters
      override def as(name: String):            Column[B]               = this
      override def decoder:                     Decoder[B]              = self.decoder.map(f)
      override def encoder:                     Encoder[B]              = (value: B) => self.encoder.encode(g(value))
      override def updateStatement:             String                  = self.updateStatement
      override def duplicateKeyUpdateStatement: String                  = self.duplicateKeyUpdateStatement
      override def values:                      Int                     = self.values
      override private[ldbc] def list:          List[Column[?]]         = self.list

  def product[B](fb: Column[B]): Column[(A, B)] =
    new Column[(A, B)]:
      override def name:  String         = s"${ self.name }, ${ fb.name }"
      override def alias: Option[String] = (self.alias, fb.alias) match
        case (Some(a), Some(b)) => Some(s"$a, $b")
        case (Some(a), None)    => Some(a)
        case (None, Some(b))    => Some(b)
        case (None, None)       => None
      override def parameters:       List[Parameter.Dynamic] = self.parameters ++ fb.parameters
      override def as(name: String): Column[(A, B)]          = this
      override def decoder:          Decoder[(A, B)]         = self.decoder.product(fb.decoder)
      override def encoder:          Encoder[(A, B)]         = self.encoder.product(fb.encoder)
      override def updateStatement:  String                  = s"${ self.updateStatement }, ${ fb.updateStatement }"
      override def duplicateKeyUpdateStatement: String =
        s"${ self.duplicateKeyUpdateStatement }, ${ fb.duplicateKeyUpdateStatement }"
      override def values: Int                    = self.values + fb.values
      override def opt:    Column[Option[(A, B)]] =
        val decoder = new Decoder[Option[(A, B)]]:
          override def offset: Int = self.decoder.offset + fb.decoder.offset
          override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, Option[(A, B)]]] =
            for
              v1E <- self.opt.decoder.decode(index, statement)
              v2E <- fb.opt.decoder.decode(index + self.decoder.offset, statement)
            yield v1E.flatMap(ap => v2E.map(bp => ap.flatMap(a => bp.map(b => (a, b)))))

        val encoder: Encoder[Option[(A, B)]] = {
          case Some((v1, v2)) => self.opt.encoder.encode(Some(v1)).product(fb.opt.encoder.encode(Some(v2)))
          case None           => self.opt.encoder.encode(None).product(fb.opt.encoder.encode(None))
        }
        Column.Impl[Option[(A, B)]](
          name,
          alias,
          decoder,
          encoder,
          Some(values),
          Some(updateStatement),
          parameters
        )
      override private[ldbc] def list: List[Column[?]] = self.list ++ fb.list

  infix def _equals[B](value: B)(using Encoder[B], A =:= Option[B]): MatchCondition[B] =
    MatchCondition(noBagQuotLabel, parameters, false, value)

  infix def _equals(value: A)(using Encoder[A]): MatchCondition[A] =
    MatchCondition(noBagQuotLabel, parameters, false, value)

  /**
   * A function that sets a WHERE condition to check whether the values match in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.id === 1L)
   *   // SELECT name, age FROM user WHERE id = ?
   * }}}
   *
   * @param value
   *   Value to compare
   * @return
   *   A query to check whether the values match in a Where statement
   */
  @targetName("matchCondition")
  def ===(value: A)(using Encoder[A]): MatchCondition[A] = _equals(value)
  @targetName("matchCondition")
  def ===[B](value: B)(using Encoder[B], A =:= Option[B]): MatchCondition[B] = _equals(value)

  infix def orMore(value: A)(using Encoder[A]): OrMore[A] = OrMore(noBagQuotLabel, parameters, false, value)
  infix def orMore[B](value: B)(using Encoder[B], A =:= Option[B]): OrMore[B] =
    OrMore(noBagQuotLabel, parameters, false, value)

  /**
   * A function that sets a WHERE condition to check whether the values are greater than or equal to in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.id >= 1L)
   *   // SELECT name, age FROM user WHERE id >= ?
   * }}}
   *
   * @param value
   *   Value to compare
   * @return
   *   A query to check whether the values are greater than or equal to in a Where statement
   */
  @targetName("_orMore")
  def >=(value: A)(using Encoder[A]): OrMore[A] = orMore(value)
  @targetName("_orMore")
  def >=[B](value: B)(using Encoder[B], A =:= Option[B]): OrMore[B] = orMore(value)

  infix def over(value: A)(using Encoder[A]): Over[A] = Over(noBagQuotLabel, parameters, false, value)
  infix def over[B](value: B)(using Encoder[B], A =:= Option[B]): Over[B] =
    Over(noBagQuotLabel, parameters, false, value)

  /**
   * A function that sets a WHERE condition to check whether the values are greater than in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.id > 1L)
   *   // SELECT name, age FROM user WHERE id > ?
   * }}}
   *
   * @param value
   *   Value to compare
   * @return
   *   A query to check whether the values are greater than in a Where statement
   */
  @targetName("_over")
  def >(value: A)(using Encoder[A]): Over[A] = over(value)
  @targetName("_over")
  def >[B](value: B)(using Encoder[B], A =:= Option[B]): Over[B] = over(value)

  infix def lessThanOrEqual(value: A)(using Encoder[A]): LessThanOrEqualTo[A] =
    LessThanOrEqualTo(noBagQuotLabel, parameters, false, value)
  infix def lessThanOrEqual[B](value: B)(using Encoder[B], A =:= Option[B]): LessThanOrEqualTo[B] =
    LessThanOrEqualTo(noBagQuotLabel, parameters, false, value)

  /**
   * A function that sets a WHERE condition to check whether the values are less than or equal to in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.id <= 1L)
   *   // SELECT name, age FROM user WHERE id <= ?
   * }}}
   *
   * @param value
   *   Value to compare
   * @return
   *   A query to check whether the values are less than or equal to in a Where statement
   */
  @targetName("_lessThanOrEqual")
  def <=(value: A)(using Encoder[A]): LessThanOrEqualTo[A] = lessThanOrEqual(value)
  @targetName("_lessThanOrEqual")
  def <=[B](value: B)(using Encoder[B], A =:= Option[B]): LessThanOrEqualTo[B] = lessThanOrEqual(value)

  infix def lessThan(value: A)(using Encoder[A]): LessThan[A] =
    LessThan(noBagQuotLabel, parameters, false, value)
  infix def lessThan[B](value: B)(using Encoder[B], A =:= Option[B]): LessThan[B] =
    LessThan(noBagQuotLabel, parameters, false, value)

  /**
   * A function that sets a WHERE condition to check whether the values are less than in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.id < 1L)
   *   // SELECT name, age FROM user WHERE id < ?
   * }}}
   *
   * @param value
   *   Value to compare
   * @return
   *   A query to check whether the values are less than in a Where statement
   */
  @targetName("_lessThan")
  def <(value: A)(using Encoder[A]): LessThan[A] = lessThan(value)
  @targetName("_lessThan")
  def <[B](value: B)(using Encoder[B], A =:= Option[B]): LessThan[B] = lessThan(value)

  infix def notEqual(value: A)(using Encoder[A]): NotEqual[A] =
    NotEqual("<>", noBagQuotLabel, parameters, false, value)
  infix def notEqual[B](value: B)(using Encoder[B], A =:= Option[B]): NotEqual[B] =
    NotEqual("<>", noBagQuotLabel, parameters, false, value)

  /**
   * A function that sets a WHERE condition to check whether the values are not equal in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.id <> 1L)
   *   // SELECT name, age FROM user WHERE id <> ?
   * }}}
   *
   * @param value
   *   Value to compare
   * @return
   *   A query to check whether the values are not equal in a Where statement
   */
  @targetName("_notEqual")
  def <>(value: A)(using Encoder[A]): NotEqual[A] = notEqual(value)
  @targetName("_notEqual")
  def <>[B](value: B)(using Encoder[B], A =:= Option[B]): NotEqual[B] = notEqual(value)

  /**
   * A function that sets a WHERE condition to check whether the values are not equal in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.id !== 1L)
   *   // SELECT name, age FROM user WHERE id != ?
   * }}}
   *
   * @param value
   *   Value to compare
   * @return
   *   A query to check whether the values are not equal in a Where statement
   */
  @targetName("_!equal")
  def !==(value: A)(using Encoder[A]): NotEqual[A] =
    NotEqual("!=", noBagQuotLabel, parameters, false, value)
  @targetName("_!equal")
  def !==[B](value: B)(using Encoder[B], A =:= Option[B]): NotEqual[B] =
    NotEqual("!=", noBagQuotLabel, parameters, false, value)

  /**
   * A function that sets a WHERE condition to check whether the values are equal in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.id IS "NULL")
   *   // SELECT name, age FROM user WHERE id IS NULL
   * }}}
   *
   * @param value
   *   Value to compare
   * @tparam B
   *   Type of value to compare
   * @return
   *   Query to check whether values are equal in a Where statement.
   */
  infix def IS[B <: "TRUE" | "FALSE" | "UNKNOWN" | "NULL"](value: B): Is[B] =
    Is[B](noBagQuotLabel, parameters, false, value)

  infix def nullSafeEqual(value: A)(using Encoder[A]): NullSafeEqual[A] =
    NullSafeEqual(noBagQuotLabel, parameters, false, value)
  infix def nullSafeEqual[B](value: B)(using Encoder[B], A =:= Option[B]): NullSafeEqual[B] =
    NullSafeEqual(noBagQuotLabel, parameters, false, value)

  /**
   * A function that sets a WHERE condition to check whether the values are equal in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.id <=> 1L)
   *   // SELECT name, age FROM user WHERE id <=> ?
   * }}}
   *
   * @param value
   *   Value to compare
   * @return
   *   A query to check whether the values are equal in a Where statement
   */
  @targetName("_nullSafeEqual")
  def <=>(value: A)(using Encoder[A]): NullSafeEqual[A] = nullSafeEqual(value)
  @targetName("_nullSafeEqual")
  def <=>[B](value: B)(using Encoder[B], A =:= Option[B]): NullSafeEqual[B] = nullSafeEqual(value)

  /**
   * A function that sets a WHERE condition to check whether the values are equal in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.id IN NonEmptyList.of(1L, 2L, 3L))
   *   // SELECT name, age FROM user WHERE id IN (?, ?, ?)
   * }}}
   *
   * @param values
   *   Value to compare
   * @return
   *   A query to check whether the values are equal in a Where statement
   */
  infix def IN(values: NonEmptyList[A])(using Encoder[A]): In[A] =
    In(noBagQuotLabel, parameters, false, values.toList*)
  infix def IN[B](values: NonEmptyList[B])(using Encoder[B], A =:= Option[B]): In[B] =
    In(noBagQuotLabel, parameters, false, values.toList*)

  /**
   * A function that sets a WHERE condition to check whether the values are equal in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.id IN (1L, 2L, 3L))
   *   // SELECT name, age FROM user WHERE id IN (?, ?, ?)
   * }}}
   *
   * @param head
   *   Value to compare
   * @param tail
   *   Value to compare
   * @return
   * A query to check whether the values are equal in a Where statement
   */
  infix def IN(head:    A, tail: A*)(using Encoder[A]):                  In[A] = self.IN(NonEmptyList.of(head, tail*))
  infix def IN[B](head: B, tail: B*)(using Encoder[B], A =:= Option[B]): In[B] = self.IN(NonEmptyList.of(head, tail*))

  /**
   * A function that sets a WHERE condition to check whether a value is included in a specified range in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.updateAt BETWEEN (LocalDateTime.now(), LocalDateTime.now()))
   *   // SELECT name, age FROM user WHERE update_at BETWEEN ? AND ?
   * }}}
   *
   * @param start
   *   Start value
   * @param end
   *   End value
   * @return
   *   A query to check whether the value is included in a specified range in a Where statement
   */
  infix def BETWEEN(start: A, end: A)(using Encoder[A]): Between[A] =
    Between(noBagQuotLabel, parameters, false, start, end)
  infix def BETWEEN[B](start: B, end: B)(using Encoder[B], A =:= Option[B]): Between[B] =
    Between(noBagQuotLabel, parameters, false, start, end)

  /**
   * A function to set a WHERE condition to check a value with an ambiguous search in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.name LIKE "Tak%")
   *   // SELECT name, age FROM user WHERE name LIKE ?
   * }}}
   *
   * @param value
   *   Value to compare
   * @return
   *   A query to check a value with an ambiguous search in a Where statement
   */
  infix def LIKE(value: A)(using Encoder[A]): Like[A] =
    Like(noBagQuotLabel, parameters, false, value)
  infix def LIKE[B](value: B)(using Encoder[B], A =:= Option[B]): Like[B] =
    Like(noBagQuotLabel, parameters, false, value)

  /**
   * A function to set a WHERE condition to check a value with an ambiguous search in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.name LIKE "Tak%" ESCAPE "!")
   *   // SELECT name, age FROM user WHERE name LIKE ? ESCAPE ?
   * }}}
   *
   * @param like
   *   Value to compare
   * @param escape
   *   Value to escape
   * @return
   *   A query to check a value with an ambiguous search in a Where statement
   */
  infix def LIKE_ESCAPE(like: A, escape: A)(using Encoder[A]): LikeEscape[A] =
    LikeEscape(noBagQuotLabel, parameters, false, like, escape)
  infix def LIKE_ESCAPE[B](like: B, escape: B)(using Encoder[B], A =:= Option[B]): LikeEscape[B] =
    LikeEscape(noBagQuotLabel, parameters, false, like, escape)

  /**
   * A function to set a WHERE condition to check values in a regular expression in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.name REGEXP "Tak.*")
   *   // SELECT name, age FROM user WHERE name REGEXP ?
   * }}}
   *
   * @param value
   *   Value to compare
   * @return
   *   A query to check values in a regular expression in a Where statement
   */
  infix def REGEXP(value: A)(using Encoder[A]): Regexp[A] =
    Regexp(noBagQuotLabel, parameters, false, value)
  infix def REGEXP[B](value: B)(using Encoder[B], A =:= Option[B]): Regexp[B] =
    Regexp(noBagQuotLabel, parameters, false, value)

  infix def leftShift(value: A)(using Encoder[A]): LeftShift[A] =
    LeftShift(noBagQuotLabel, parameters, false, value)
  infix def leftShift[B](value: B)(using Encoder[B], A =:= Option[B]): LeftShift[B] =
    LeftShift(noBagQuotLabel, parameters, false, value)

  /**
   * A function to set a WHERE condition to check whether the values are shifted to the left in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.id << 1L)
   *   // SELECT name, age FROM user WHERE id << ?
   * }}}
   *
   * @param value
   *   Value to compare
   * @return
   *   A query to check whether the values are shifted to the left in a Where statement
   */
  @targetName("_leftShift")
  def <<(value: A)(using Encoder[A]): LeftShift[A] = leftShift(value)
  @targetName("_leftShift")
  def <<[B](value: B)(using Encoder[B], A =:= Option[B]): LeftShift[B] = leftShift(value)

  infix def rightShift(value: A)(using Encoder[A]): RightShift[A] =
    RightShift[A](noBagQuotLabel, parameters, false, value)
  infix def rightShift[B](value: B)(using Encoder[B], A =:= Option[B]): RightShift[B] =
    RightShift(noBagQuotLabel, parameters, false, value)

  /**
   * A function to set a WHERE condition to check whether the values are shifted to the right in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.id >> 1L)
   *   // SELECT name, age FROM user WHERE id >> ?
   * }}}
   *
   * @param value
   *   Value to compare
   * @return
   *   A query to check whether the values are shifted to the right in a Where statement
   */
  @targetName("_rightShift")
  def >>(value: A)(using Encoder[A]): RightShift[A] = rightShift(value)
  @targetName("_rightShift")
  def >>[B](value: B)(using Encoder[B], A =:= Option[B]): RightShift[B] = rightShift(value)

  /**
   * A function to set a WHERE condition to check whether the values are added in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.id DIV(1L, 2L))
   *   // SELECT name, age FROM user WHERE id DIV ? = ?
   * }}}
   *
   * @param cond
   *   Condition to check
   * @param result
   *   Result to compare
   * @return
   *   A query to check whether the values are added in a Where statement
   */
  infix def DIV(cond: A, result: A)(using Encoder[A]): Div[A] =
    Div(noBagQuotLabel, parameters, false, cond, result)
  infix def DIV[B](cond: B, result: B)(using Encoder[B], A =:= Option[B]): Div[B] =
    Div(noBagQuotLabel, parameters, false, cond, result)

  /**
   * A function to set the WHERE condition for modulo operations in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.id MOD(1L, 2L))
   *   // SELECT name, age FROM user WHERE id MOD ? = ?
   * }}}
   *
   * @param cond
   *   Condition to check
   * @param result
   *   Result to compare
   * @return
   *   A query to check the modulo operation in a Where statement
   */
  infix def MOD(cond: A, result: A)(using Encoder[A]): Mod[A] =
    Mod("MOD", noBagQuotLabel, parameters, false, cond, result)
  infix def MOD[B](cond: B, result: B)(using Encoder[B], A =:= Option[B]): Mod[B] =
    Mod("MOD", noBagQuotLabel, parameters, false, cond, result)

  infix def mod(cond: A, result: A)(using Encoder[A]): Mod[A] =
    Mod("%", noBagQuotLabel, parameters, false, cond, result)
  infix def mod[B](cond: B, result: B)(using Encoder[B], A =:= Option[B]): Mod[B] =
    Mod("%", noBagQuotLabel, parameters, false, cond, result)

  /**
   * A function to set the WHERE condition for modulo operations in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.id %(1L, 2L))
   *   // SELECT name, age FROM user WHERE id % ? = ?
   * }}}
   *
   * @param cond
   *   Condition to check
   * @param result
   *   Result to compare
   * @return
   *   A query to check the modulo operation in a Where statement
   */
  @targetName("_mod")
  def %(cond: A, result: A)(using Encoder[A]): Mod[A] = mod(cond, result)
  @targetName("_mod")
  def %[B](cond: B, result: B)(using Encoder[B], A =:= Option[B]): Mod[B] = mod(cond, result)

  infix def bitXOR(value: A)(using Encoder[A]): BitXOR[A] =
    BitXOR(noBagQuotLabel, parameters, false, value)
  infix def bitXOR[B](value: B)(using Encoder[B], A =:= Option[B]): BitXOR[B] =
    BitXOR(noBagQuotLabel, parameters, false, value)

  /**
   * A function to set the WHERE condition for bitwise XOR operations in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.id ^ 1L)
   *   // SELECT name, age FROM user WHERE id ^ ?
   * }}}
   *
   * @param value
   *   Value to compare
   * @return
   *   A query to check the bitwise XOR operation in a Where statement
   */
  @targetName("_bitXOR")
  def ^(value: A)(using Encoder[A]): BitXOR[A] = bitXOR(value)
  @targetName("_bitXOR")
  def ^[B](value: B)(using Encoder[B], A =:= Option[B]): BitXOR[B] = bitXOR(value)

  infix def bitFlip(value: A)(using Encoder[A]): BitFlip[A] =
    BitFlip(noBagQuotLabel, parameters, false, value)
  infix def bitFlip[B](value: B)(using Encoder[B], A =:= Option[B]): BitFlip[B] =
    BitFlip(noBagQuotLabel, parameters, false, value)

  /**
   * A function to set the WHERE condition for bitwise NOT operations in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name *: user.age).where(_.id ~ 1L)
   *   // SELECT name, age FROM user WHERE id ~ ?
   * }}}
   *
   * @param value
   *   Value to compare
   * @return
   *   A query to check the bitwise NOT operation in a Where statement
   */
  @targetName("_bitFlip")
  def ~(value: A)(using Encoder[A]): BitFlip[A] = bitFlip(value)
  @targetName("_bitFlip")
  def ~[B](value: B)(using Encoder[B], A =:= Option[B]): BitFlip[B] = bitFlip(value)

  infix def combine(other: Column[A])(using Codec[A]): Column.MultiColumn[A] =
    Column.MultiColumn[A]("+", this, other)

  /**
   * A function to combine columns in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name ++ user.age)
   *   // SELECT name + age FROM user
   * }}}
   *
   * @param other
   *   Column to combine
   * @return
   *   A query to combine columns in a SELECT statement
   */
  @targetName("_combine")
  def ++(other: Column[A])(using Codec[A]): Column.MultiColumn[A] = combine(other)

  infix def deduct(other: Column[A])(using Codec[A]): Column.MultiColumn[A] =
    Column.MultiColumn[A]("-", this, other)

  /**
   * A function to subtract columns in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name -- user.age)
   *   // SELECT name - age FROM user
   * }}}
   *
   * @param other
   *   Column to subtract
   * @return
   *   A query to subtract columns in a SELECT statement
   */
  @targetName("_deduct")
  def --(other: Column[A])(using Codec[A]): Column.MultiColumn[A] = deduct(other)

  infix def multiply(other: Column[A])(using Codec[A]): Column.MultiColumn[A] =
    Column.MultiColumn[A]("*", this, other)

  /**
   * A function to multiply columns in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name * user.age)
   *   // SELECT name * age FROM user
   * }}}
   *
   * @param other
   *   Column to multiply
   * @return
   *   A query to multiply columns in a SELECT statement
   */
  @targetName("_multiply")
  def *(other: Column[A])(using Codec[A]): Column.MultiColumn[A] = multiply(other)

  infix def smash(other: Column[A])(using Codec[A]): Column.MultiColumn[A] =
    Column.MultiColumn[A]("/", this, other)

  /**
   * A function to divide columns in a SELECT statement.
   *
   * {{{
   *   TableQuery[User].select(user => user.name / user.age)
   *   // SELECT name / age FROM user
   * }}}
   *
   * @param other
   *   Column to divide
   * @return
   *   A query to divide columns in a SELECT statement
   */
  @targetName("_smash")
  def /(other: Column[A])(using Codec[A]): Column.MultiColumn[A] = smash(other)

  /** This column plus `value`, which is bound as a parameter: `column + ?`. */
  @targetName("_plusValue")
  def +(value: A)(using Codec[A]): Column[A] = Column.Operated("+", this, value)

  /** This column minus `value`, which is bound as a parameter: `column - ?`. */
  @targetName("_minusValue")
  def -(value: A)(using Codec[A]): Column[A] = Column.Operated("-", this, value)

  /** This column times `value`, which is bound as a parameter: `column * ?`. */
  @targetName("_timesValue")
  def *(value: A)(using Codec[A]): Column[A] = Column.Operated("*", this, value)

  /** This column divided by `value`, which is bound as a parameter: `column / ?`. */
  @targetName("_divideValue")
  def /(value: A)(using Codec[A]): Column[A] = Column.Operated("/", this, value)

  /**
   * Assigns `value` to this column in an UPDATE: `column = ?`.
   *
   * {{{
   *   TableQuery[City].update(city => city.district := "Tokyo-to")
   * }}}
   */
  @targetName("_assignValue")
  def :=(value: A)(using encoder: Encoder[A]): Assignment =
    Assignment(s"$name = ?", Parameter.Dynamic.many(encoder.encode(value)))

  /**
   * Assigns the expression `expression` to this column in an UPDATE, such as an expression of its
   * own value.
   *
   * {{{
   *   TableQuery[City].update(city => city.population := city.population + 1)
   * }}}
   */
  @targetName("_assignExpression")
  def :=(expression: Column[A]): Assignment =
    Assignment(s"$name = ${ expression.name }", expression.parameters)

  /** List of sub query methods */
  infix def _equals(value: SQL): SubQuery[A] =
    SubQuery[A]("=", noBagQuotLabel, parameters, value)

  /**
   * A function to perform a comparison with the column of interest using a subquery.
   *
   * {{{
   *   val sub: SQL = ???
   *   TableQuery[User].select(user => user.name *: user.age).where(_.id === sub)
   *   // SELECT name, age FROM user WHERE id = (SELECT ...)
   * }}}
   *
   * @param value
   *   Value to compare
   * @return
   *   A query to compare with the column of interest using a subquery
   */
  @targetName("subQueryEquals")
  def ===(value: SQL): SubQuery[A] = _equals(value)

  infix def orMore(value: SQL): SubQuery[A] =
    SubQuery[A](">=", noBagQuotLabel, parameters, value)

  @targetName("subQueryOrMore")
  def >=(value: SQL): SubQuery[A] = orMore(value)

  infix def over(value: SQL): SubQuery[A] =
    SubQuery[A](">", noBagQuotLabel, parameters, value)

  @targetName("subQueryOver")
  def >(value: SQL): SubQuery[A] = over(value)

  infix def lessThanOrEqual(value: SQL): SubQuery[A] =
    SubQuery[A]("<=", noBagQuotLabel, parameters, value)

  @targetName("subQueryLessThanOrEqual")
  def <=(value: SQL): SubQuery[A] = lessThanOrEqual(value)

  infix def lessThan(value: SQL): SubQuery[A] =
    SubQuery[A]("<", noBagQuotLabel, parameters, value)

  @targetName("subQueryLessThan")
  def <(value: SQL): SubQuery[A] = lessThan(value)

  infix def notEqual(value: SQL): SubQuery[A] =
    SubQuery[A]("<>", noBagQuotLabel, parameters, value)

  @targetName("subQueryNotEqual")
  def <>(value: SQL): SubQuery[A] = notEqual(value)

  infix def IN(value: SQL): SubQuery[A] =
    SubQuery[A]("IN", noBagQuotLabel, parameters, value)

  /** List of join query methods */
  infix def _equals(other: Column[?]): Expression = JoinQuery("=", this, other)

  @targetName("joinEqual")
  def ===(other: Column[?]): Expression = _equals(other)

  infix def orMore(other: Column[?]): Expression = JoinQuery(">=", this, other)

  @targetName("joinOrMore")
  def >=(other: Column[?]): Expression = orMore(other)

  infix def over(other: Column[?]): Expression = JoinQuery(">", this, other)

  @targetName("joinOver")
  def >(other: Column[?]): Expression = over(other)

  infix def lessThanOrEqual(other: Column[?]): Expression = JoinQuery("<=", this, other)

  @targetName("joinLessThanOrEqual")
  def <=(other: Column[?]): Expression = lessThanOrEqual(other)

  infix def lessThan(other: Column[?]): Expression = JoinQuery("<", this, other)

  @targetName("joinLessThan")
  def <(other: Column[?]): Expression = lessThan(other)

  infix def notEqual(other: Column[?]): Expression = JoinQuery("<>", this, other)

  @targetName("joinNotEqual")
  def <>(other: Column[?]): Expression = notEqual(other)

  @targetName("join!Equal")
  def !==(other: Column[?]): Expression = JoinQuery("!=", this, other)

  override def toString: String = name

object Column extends TwiddleSyntax[Column]:

  /**
   * The JSON functions of a column, available when the values of the column are stored as JSON, which a given
   * [[JsonDocument]] shows. They are on every column so that a column that is not stored as JSON reports how to give
   * them, instead of reporting that they do not exist.
   */
  extension [A](column: Column[A])

    /** See [[JsonColumn.extract]]. */
    def extract[T](path: String)(using JsonDocument[A], Codec[T]): Column[T] = JsonColumn(column).extract[T](path)

    /** See [[JsonColumn.extractJson]]. */
    def extractJson[T](path: String)(using JsonDocument[A], Codec[T]): Column[T] =
      JsonColumn(column).extractJson[T](path)

    /** See [[JsonColumn.length]]. */
    def length(using JsonDocument[A]): Column[Int] = JsonColumn(column).length

    /** See [[JsonColumn.length]]. */
    def length(path: String)(using JsonDocument[A]): Column[Int] = JsonColumn(column).length(path)

    /** See [[JsonColumn.set]]. */
    def set[V <: JsonColumn.Scalar](path: String, value: V)(using JsonDocument[A], Encoder[V]): Column[A] =
      JsonColumn(column).set(path, value)

    /** See [[JsonColumn.replace]]. */
    def replace[V <: JsonColumn.Scalar](path: String, value: V)(using JsonDocument[A], Encoder[V]): Column[A] =
      JsonColumn(column).replace(path, value)

    /** See [[JsonColumn.setJson]]. */
    def setJson[V](path: String, value: V)(using JsonDocument[A], Codec.Json[V]): Column[A] =
      JsonColumn(column).setJson(path, value)

    /** See [[JsonColumn.replaceJson]]. */
    def replaceJson[V](path: String, value: V)(using JsonDocument[A], Codec.Json[V]): Column[A] =
      JsonColumn(column).replaceJson(path, value)

    /** See [[JsonColumn.remove]]. */
    def remove(path: String, paths: String*)(using JsonDocument[A]): Column[A] = JsonColumn(column).remove(path, paths*)

    /** See [[JsonColumn.contains]]. */
    def contains(candidate: String)(using JsonDocument[A]): Expression = JsonColumn(column).contains(candidate)

    /** See [[JsonColumn.contains]]. */
    def contains(candidate: String, path: String)(using JsonDocument[A]): Expression =
      JsonColumn(column).contains(candidate, path)

    /** See [[JsonColumn.overlaps]]. */
    def overlaps(candidate: String)(using JsonDocument[A]): Expression = JsonColumn(column).overlaps(candidate)

    /** See [[JsonColumn.overlaps]]. */
    def overlaps(candidate: String, path: String)(using JsonDocument[A]): Expression =
      JsonColumn(column).overlaps(candidate, path)

    /** See [[JsonColumn.memberOf]]. */
    def memberOf[V <: JsonColumn.Scalar](path: String, value: V)(using JsonDocument[A], Encoder[V]): Expression =
      JsonColumn(column).memberOf(path, value)

    /** See [[JsonColumn.memberOf]]. */
    def memberOf[V <: JsonColumn.Scalar](value: V)(using JsonDocument[A], Encoder[V]): Expression =
      JsonColumn(column).memberOf(value)

    /** See [[JsonColumn.containsPath]]. */
    def containsPath(path: String)(using JsonDocument[A]): Expression = JsonColumn(column).containsPath(path)

  extension (column: Column[String])

    /** The JSON functions of a `String` column that holds JSON documents. */
    def asJson: JsonColumn[String] = JsonColumn(column)

  extension (column: Column[Option[String]])

    /** The JSON functions of an optional `String` column that holds JSON documents. */
    @targetName("asJsonOption")
    def asJson: JsonColumn[Option[String]] = JsonColumn(column)

  type Extract[A] <: Tuple = A match
    case Column[t]               => t *: EmptyTuple
    case Column[t] *: EmptyTuple => t *: EmptyTuple
    case Column[t] *: ts         => t *: Extract[ts]

  given InvariantSemigroupal[Column] with
    override def imap[A, B](fa:    Column[A])(f:  A => B)(g: B => A): Column[B]      = fa.imap(f)(g)
    override def product[A, B](fa: Column[A], fb: Column[B]):         Column[(A, B)] = fa.product(fb)

  case class Pure[A](value: A) extends Column[A]:
    override def name:             String         = ""
    override def alias:            Option[String] = None
    override def as(name: String): Column[A]      = this
    override def decoder:          Decoder[A]     = new Decoder[A]:
      override def offset:                                Int                                   = 0
      override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, A]] =
        ResultSetIO.pure(Right(value))
    override def encoder:                     Encoder[A]      = (_: A) => Encoder.Encoded.success(List.empty)
    override def insertStatement:             String          = ""
    override def updateStatement:             String          = ""
    override def duplicateKeyUpdateStatement: String          = ""
    override def values:                      Int             = 0
    override private[ldbc] def list:          List[Column[?]] = List.empty

  def apply[A](name: String)(using Decoder[A], Encoder[A]): Column[A] =
    Impl[A](name)

  /**
   * Reads the whole row of `column` on the optional side of a join as `None` when the row is missing,
   * that is when every one of its columns is `NULL`, and as `Some(row)` otherwise, so a row that
   * exists but ends with a `NULL` column is still `Some`.
   */
  private[ldbc] def optionalRow[A](column: Column[A]): Decoder[Option[A]] = new Decoder[Option[A]]:
    override def offset: Int = column.decoder.offset
    override def decode(index: Int, statement: String): ResultSetIO[Either[Decoder.Error, Option[A]]] =
      val allNull = (index until index + offset).foldLeft(ResultSetIO.pure(true)) { (acc, at) =>
        acc.flatMap(all =>
          if all then ResultSetIO.getString(at).flatMap(_ => ResultSetIO.wasNull()) else ResultSetIO.pure(false)
        )
      }
      allNull.flatMap {
        case true  => ResultSetIO.pure(Right(None))
        case false => column.decoder.decode(index, statement).map(_.map(Some(_)))
      }

  /**
   * The column `column` on the optional side of a join, whose row may be missing.
   *
   * A column that already holds an `Option` stays a single `Option`: its value is `None` when the
   * row is missing or the value is `NULL`, and `Some(value)` otherwise, matching the type the
   * optional side gives it. A plain `opt` would nest it as `Some(Some(value))`.
   */
  private[ldbc] def optional(column: Column[?]): Column[Option[Any]] =
    val opt = column.asInstanceOf[Column[Any]].opt
    Impl[Option[Any]](
      opt.name,
      opt.alias,
      opt.decoder.map {
        case Some(inner: Option[?]) => inner
        case other                  => other
      },
      opt.encoder,
      Some(opt.values),
      Some(opt.updateStatement),
      opt.parameters
    )

  def apply[A](name: String, alias: String)(using Decoder[A], Encoder[A]): Column[A] =
    Impl[A](name, s"$alias.`$name`")

  /**
   * Function to construct a function that is registered as reserved in MySQL.
   * 
   * @param name
   *   Name of the function
   * @tparam A
   *   Type of the function
   */
  def function[A](name: String)(using decoder: Decoder[A], encoder: Encoder[A]): Column[A] =
    Impl[A](s"$name", None, decoder, encoder)

  /**
   * Generate a function column whose SQL contains `?` placeholders, together with the values bound to them.
   *
   * Use this instead of writing a value into `name`, so that the value is sent as a bind parameter and can never change
   * the structure of the statement.
   *
   * @param name
   *   SQL of the function, with a `?` for each bound value
   * @param parameters
   *   Values bound to the placeholders in `name`, in order
   * @tparam A
   *   Type of the function
   */
  def function[A](name: String, parameters: List[Parameter.Dynamic])(using
    decoder: Decoder[A],
    encoder: Encoder[A]
  ): Column[A] =
    Impl[A](name, None, decoder, encoder, params = parameters)

  private[ldbc] case class Impl[A](
    name:    String,
    alias:   Option[String],
    decoder: Decoder[A],
    encoder: Encoder[A],
    length:  Option[Int]             = None,
    update:  Option[String]          = None,
    params:  List[Parameter.Dynamic] = List.empty
  ) extends Column[A]:
    override def parameters:       List[Parameter.Dynamic] = params
    override def as(name: String): Column[A]               =
      this.copy(alias = Some(name))
    override def values:                      Int    = length.getOrElse(1)
    override def updateStatement:             String = update.getOrElse(s"$name = ?")
    override def duplicateKeyUpdateStatement: String = s"$name = VALUES(${ alias.getOrElse(name) })"

  object Impl:
    def apply[A](name: String)(using decoder: Decoder[A], encoder: Encoder[A]): Column[A] =
      Impl[A](s"`$name`", None, decoder, encoder)

    def apply[A](name: String, alias: String)(using decoder: Decoder[A], encoder: Encoder[A]): Column[A] =
      Impl[A](s"`$name`", Some(alias), decoder, encoder)

  private[ldbc] case class Opt[A](
    name:     String,
    alias:    Option[String],
    _decoder: Decoder[A],
    _encoder: Encoder[A],
    params:   List[Parameter.Dynamic] = List.empty
  ) extends Column[Option[A]]:
    override def parameters:       List[Parameter.Dynamic] = params
    override def as(name: String): Column[Option[A]]       = this.copy(alias = Some(s"$name.${ this.name }"))
    override def decoder:          Decoder[Option[A]]      = _decoder.opt
    override def encoder:          Encoder[Option[A]]      = {
      case Some(v) => _encoder.encode(v)
      case None    => Encoder.Encoded.success(List(None))
    }
    override def updateStatement:             String = s"$name = ?"
    override def duplicateKeyUpdateStatement: String = s"$name = VALUES(${ alias.getOrElse(name) })"

  /**
   * A column combined with a value by an arithmetic operator, the value being bound as a parameter.
   * It is written unqualified in an UPDATE, as `column + ?`, and qualified in a SELECT.
   */
  private[ldbc] case class Operated[A](flag: String, left: Column[A], value: A)(using codec: Codec[A])
    extends Column[A]:
    override def name:       String                  = s"${ left.name } $flag ?"
    override def alias:      Option[String]          = Some(s"${ left.alias.getOrElse(left.name) } $flag ?")
    override def parameters: List[Parameter.Dynamic] =
      left.parameters ++ Parameter.Dynamic.many(codec.asEncoder.encode(value))
    override def as(name: String):            Column[A]  = this
    override def decoder:                     Decoder[A] = codec.asDecoder
    override def encoder:                     Encoder[A] = codec.asEncoder
    override def updateStatement:             String     = s"$name = ?"
    override def duplicateKeyUpdateStatement: String     = s"$name = VALUES(${ alias.getOrElse(name) })"

  private[ldbc] case class MultiColumn[A](
    flag:  String,
    left:  Column[A],
    right: Column[A]
  )(using codec: Codec[A])
    extends Column[A]:
    override def name:  String         = s"${ left.noBagQuotLabel } $flag ${ right.noBagQuotLabel }"
    override def alias: Option[String] = Some(
      s"${ left.alias.getOrElse(left.name) } $flag ${ right.alias.getOrElse(right.name) }"
    )
    override def parameters:                  List[Parameter.Dynamic] = left.parameters ++ right.parameters
    override def as(name: String):            Column[A]               = this
    override def decoder:                     Decoder[A]              = codec.asDecoder
    override def encoder:                     Encoder[A]              = codec.asEncoder
    override def insertStatement:             String                  = ""
    override def updateStatement:             String                  = ""
    override def duplicateKeyUpdateStatement: String                  = ""

  private[ldbc] case class Count(
    _name:  String,
    _alias: Option[String],
    params: List[Parameter.Dynamic] = List.empty
  )(using codec: Codec[Int])
    extends Column[Int]:
    override def parameters:                  List[Parameter.Dynamic] = params
    override def name:                        String                  = s"COUNT($_name)"
    override def alias:                       Option[String]          = _alias.map(a => s"COUNT($a)")
    override def as(name: String):            Column[Int]             = this.copy(s"$name.${ _name }")
    override def decoder:                     Decoder[Int]            = codec.asDecoder
    override def encoder:                     Encoder[Int]            = codec.asEncoder
    override def toString:                    String                  = name
    override def insertStatement:             String                  = ""
    override def updateStatement:             String                  = ""
    override def duplicateKeyUpdateStatement: String                  = ""
