/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.sql

/**
 * copied from skunk:
 * https://github.com/typelevel/skunk/blob/main/modules/core/shared/src/main/scala/util/Pretty.scala
 */
private[ldbc] object Pretty:

  /**
   * The system property that renders exception messages with the emoji margin and ANSI colours.
   * Messages are plain text unless it is set to `true`.
   */
  val DecorateProperty: String = "ldbc.exception.decorate"

  private val ansiEscape = "\u001b\\[[0-9;]*m".r

  /** Whether exception messages are currently rendered with decoration, read from [[DecorateProperty]]. */
  def decorated: Boolean = isEnabled(sys.props.get(DecorateProperty))

  /** Whether a value of [[DecorateProperty]] enables the decoration; only `true`, ignoring case, does. */
  def isEnabled(value: Option[String]): Boolean = value.exists(_.trim.equalsIgnoreCase("true"))

  /**
   * Renders the sections of an exception message followed by its one-line summary. Decorated, every
   * line gets the emoji margin and the ANSI colours are kept; otherwise the colours are removed.
   */
  def render(sections: String, summary: String, decorated: Boolean): String =
    val margin   = if decorated then "🔥  " else ""
    val rendered = sections.linesIterator.map(margin + _).mkString("\n", "\n", s"\n\n$summary")
    if decorated then rendered else ansiEscape.replaceAllIn(rendered, "")

  def wrap(w: Int, s: String, delim: String = "\n"): String =
    if w >= s.length then s
    else
      s.lastIndexWhere(_ == ' ', w) match
        case -1 => wrap(w + 1, s, delim)
        case n  =>
          val (s1, s2) = s.splitAt(n)
          s1 + delim + wrap(w, s2.trim, delim)
