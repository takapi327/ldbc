/**
 *  This file is part of the ldbc.
 *  For the full copyright and license information,
 *  please view the LICENSE file that was distributed with this source code.
 */

import sbt.*

import org.typelevel.sbt.gha.GenerativePlugin.autoImport.*
import org.typelevel.sbt.TypelevelSitePlugin.autoImport.*

import JavaVersions.*
import SbtVersions.*
import ScalaVersions.*

object Workflows {

  val sbtScripted: Def.Initialize[WorkflowJob] = Def.setting(
    WorkflowJob(
      "sbtScripted",
      "sbt scripted",
      githubWorkflowJobSetup.value.toList ::: List(
        WorkflowStep.Run(
          List("sbt +publishLocal"),
          name = Some("sbt publishLocal")
        ),
        WorkflowStep.Run(
          List("sbt scripted"),
          name = Some("sbt scripted")
        ),
        WorkflowStep.Run(
          List(s"sbt '++ $scala38' ldbc-plugin/scripted"),
          name = Some(s"sbt scripted (sbt $sbt2)")
        ),
        WorkflowStep.Run(
          List(
            s"""sbt '++ $scala38' 'set LocalProject("ldbc-plugin") / scriptedSbt := "$sbtLatest"' ldbc-plugin/scripted"""
          ),
          name = Some(s"sbt scripted (sbt $sbtLatest)")
        )
      ),
      scalas = List(scala3),
      javas  = List(JavaSpec.corretto(java17), JavaSpec.corretto(java21))
    )
  )

  /**
   * Checks the headers and formatting and generates the API documentation of the Scala Native projects.
   *
   * sbt-typelevel runs these steps on the first OS of the matrix only, ubuntu-22.04, but the Scala Native
   * projects are built on ubuntu-24.04 only, so the sources that exist only for Scala Native (the epoll and
   * kqueue engines or the s2n TLS of `ldbc-net`, for example) were never checked. This runs them there, on
   * the same Java version as the generated steps.
   */
  val nativeChecks: WorkflowStep.Sbt = WorkflowStep.Sbt(
    commands = List("headerCheckAll", "scalafmtCheckAll", "doc"),
    name     = Some("Check headers and formatting and generate API documentation (Scala Native)"),
    cond     = Some(s"matrix.project == 'ldbcNative' && matrix.java == '${ JavaSpec.corretto(java17).render }'")
  )

  val dockerRun: WorkflowStep.Run = WorkflowStep.Run(
    commands = List("docker compose up -d"),
    name     = Some("Start up MySQL on Docker")
  )

  val brewUpdate: WorkflowStep.Run = WorkflowStep.Run(
    commands = List(s"${ Brew.linuxBin } update"),
    name     = Some("Update Homebrew"),
    cond     = Some("matrix.project == 'ldbcNative'")
  )

  val brewInstall: WorkflowStep.Run = WorkflowStep.Run(
    commands = List(s"${ Brew.linuxBin } install ${ Brew.formulas.mkString(" ") }"),
    name     = Some("Install brew formulae (ubuntu)"),
    cond     = Some("(matrix.project == 'ldbcNative') && startsWith(matrix.os, 'ubuntu')")
  )

  val dockerStop: WorkflowStep.Run = WorkflowStep.Run(
    commands = List("docker compose down"),
    name     = Some("Stop MySQL on Docker")
  )

  val testMySQL9: WorkflowStep.Sbt = WorkflowStep.Sbt(
    commands = List("test"),
    name     = Some("Test (MySQL 9.x)"),
    env      = Map(
      "MYSQL_PORT"    -> "13306",
      "MYSQL_VERSION" -> "9.6.0"
    )
  )

  val testMySQL8: WorkflowStep.Sbt = WorkflowStep.Sbt(
    commands = List("test"),
    name     = Some("Test (MySQL 8.x)"),
    env      = Map(
      "MYSQL_PORT"    -> "13307",
      "MYSQL_VERSION" -> "8.4.7"
    )
  )

  val archiveSite: Def.Initialize[Seq[WorkflowStep]] = Def.setting {
    val cond = tlSitePublish.value.headOption.flatMap(_.cond)
    Seq(
      WorkflowStep.Sbt(
        commands = List("docs/tlSite"),
        name     = Some("Generate site (archive)"),
        env      = Map("LDBC_DOCS_ARCHIVE" -> "true"),
        cond     = cond
      ),
      WorkflowStep.Use(
        UseRef.Public(
          "peaceiris",
          "actions-gh-pages",
          "v4.0.0"
        ),
        name   = Some("Publish site (archive)"),
        params = Map(
          "github_token"    -> "${{ secrets.GITHUB_TOKEN }}",
          "publish_dir"     -> s"docs/target/docs/site/${ LdbcVersions.latest }",
          "destination_dir" -> LdbcVersions.latest,
          "keep_files"      -> "true"
        ),
        cond = cond
      )
    )
  }

  val sbtCoverageReport: Def.Initialize[WorkflowJob] = Def.setting(
    WorkflowJob(
      id     = "coverage",
      name   = "Generate coverage report",
      javas  = List(githubWorkflowJavaVersions.value.last),
      scalas = githubWorkflowScalaVersions.value.toList,
      steps  = List(WorkflowStep.Checkout) ++ List(dockerRun) ++ WorkflowStep.SetupJava(
        List(githubWorkflowJavaVersions.value.last)
      ) ++ githubWorkflowGeneratedCacheSteps.value ++ List(
        WorkflowStep.Sbt(List("coverage", "ldbcJVM/test", "coverageAggregate")),
        dockerStop,
        WorkflowStep.Use(
          UseRef.Public(
            "codecov",
            "codecov-action",
            "v4"
          ),
          params = Map(
            "flags" -> List("${{matrix.scala}}").mkString(",")
          ),
          env = Map(
            "CODECOV_TOKEN" -> "${{secrets.CODECOV_TOKEN}}"
          )
        )
      )
    )
  )
}
