/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.dsl.exception

import cats.syntax.all.*

import ldbc.sql.Pretty

/**
 * The superclass of all exceptions thrown by the ldbc DSL.
 *
 * @param message the human-readable error description
 * @param detail  additional detail about the error
 * @param hint    a hint on how to resolve the error
 * @param sql     the SQL statement that triggered the error, if applicable
 */
class LdbcException(
  message: String,
  detail:  Option[String] = None,
  hint:    Option[String] = None,
  val sql: Option[String] = None
) extends Exception:

  def title: String = "ldbc Exception"

  protected def width = 80 // wrap here
  private def wrap(w: Int, s: String, delim: String): String =
    if w >= s.length then s
    else
      s.lastIndexWhere(_ == ' ', w) match
        case -1 => wrap(w + 1, s, delim)
        case n  =>
          val (s1, s2) = s.splitAt(n)
          s1 + delim + wrap(w, s2.trim, delim)

  protected def labeled(label: String, s: String): String =
    if s.isEmpty then ""
    else
      "\n|" +
        label + Console.CYAN + wrap(
          width - label.length,
          s,
          s"${ Console.RESET }\n${ Console.CYAN }" + label.map(_ => ' ')
        ) + Console.RESET

  protected def header: String = title

  protected def body: String =
    s"""
       |${ labeled("  Problem: ", message) }${ detail.map(str => "\n|  Detail: " + str).getOrElse("") }${ hint
        .map(str => "\n|    Hint: " + str)
        .getOrElse("") }
       |""".stripMargin

  protected def statementSection: String =
    sql.fold("") { sql =>
      s"""|
          |The statement under consideration is
          |
          |  ${ Console.GREEN }$sql${ Console.RESET }
          |""".stripMargin
    }

  protected def sections: List[String] =
    List(header, body, statementSection)

  /** Renders the message, with the emoji margin and ANSI colours when `decorated`. */
  private[ldbc] def render(decorated: Boolean): String =
    Pretty.render(sections.combineAll, s"${ getClass.getName }: $message", decorated)

  /** The message as plain text, or decorated when the `ldbc.exception.decorate` system property is `true`. */
  final override def getMessage: String = render(Pretty.decorated)
