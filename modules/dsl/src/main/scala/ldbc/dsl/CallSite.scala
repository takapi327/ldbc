/**
 * Copyright (c) 2023-2026 by Takahiko Tominaga
 * This software is licensed under the MIT License (MIT).
 * For more information see LICENSE or https://opensource.org/licenses/MIT
 */

package ldbc.dsl

import scala.quoted.*

/**
 * The place in user code where a DBIO was built or run, captured at compile time.
 *
 * A given instance is generated at every call site that asks for one, so methods such as `unsafe`
 * or `readOnly` record where they were called without any runtime cost. When a method that asks
 * for a `CallSite` is itself called from a method with a `using CallSite` parameter, the outer
 * call site is passed through instead.
 *
 * @param className  the JVM binary name of the enclosing class
 * @param methodName the name of the enclosing method, or `<init>` in a class body
 * @param file       the name of the source file
 * @param line       the 1-based line number
 */
final case class CallSite(className: String, methodName: String, file: String, line: Int):

  /** The call site as a stack trace element, so that IDEs and log viewers can link to it. */
  def toStackTraceElement: StackTraceElement = new StackTraceElement(className, methodName, file, line)

object CallSite:

  /** Generates the call site of the expression that asks for a `CallSite`. */
  inline given generate: CallSite = ${ generateImpl }

  private def generateImpl(using Quotes): Expr[CallSite] =
    import quotes.reflect.*

    def isPackage(symbol: Symbol): Boolean =
      symbol.isNoSymbol || symbol.isPackageDef || symbol.flags.is(Flags.Package)

    def isNamedClass(symbol: Symbol): Boolean =
      !isPackage(symbol) && symbol.isClassDef && !symbol.name.startsWith("$anon")

    def enclosing(symbol: Symbol): List[Symbol] =
      Iterator.iterate(symbol)(_.owner).takeWhile(owner => !isPackage(owner)).toList

    def binaryName(symbol: Symbol): String =
      enclosing(symbol.owner).find(isNamedClass) match
        case Some(owner) => s"${ binaryName(owner) }$$${ symbol.name }"
        case None        =>
          val pkg = Iterator.iterate(symbol.owner)(_.owner).find(isPackage).filterNot(_.isNoSymbol)
          pkg.map(_.fullName).filterNot(name => name.isEmpty || name == "<empty>") match
            case Some(name) => s"$name.${ symbol.name }"
            case None       => symbol.name

    val position = Position.ofMacroExpansion
    val owners   = enclosing(Symbol.spliceOwner)

    val enclosingClass = owners.find(isNamedClass)
    val methodName     = owners
      .takeWhile(owner => !isNamedClass(owner))
      .find(owner => owner.isDefDef && !owner.name.startsWith("$anonfun"))
      .map(_.name)
      .getOrElse("<init>")
    val className = enclosingClass.map(binaryName).getOrElse("<unknown>")

    '{
      CallSite(
        ${ Expr(className) },
        ${ Expr(methodName) },
        ${ Expr(position.sourceFile.name) },
        ${ Expr(position.startLine + 1) }
      )
    }
