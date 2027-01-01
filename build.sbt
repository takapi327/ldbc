/**
 *  This file is part of the ldbc.
 *  For the full copyright and license information,
 *  please view the LICENSE file that was distributed with this source code.
 */

import com.typesafe.tools.mima.core.*
import BuildSettings.*
import Implicits.*
import JavaVersions.*
import ProjectKeys.*
import ScalaVersions.*
import Workflows.*

ThisBuild / tlBaseVersion              := LdbcVersions.latest
ThisBuild / tlFatalWarnings            := true
ThisBuild / projectName                := "ldbc"
ThisBuild / scalaVersion               := scala3
ThisBuild / crossScalaVersions         := Seq(scala3, scala39)
ThisBuild / githubWorkflowJavaVersions := Seq(
  JavaSpec.corretto(java17),
  JavaSpec.corretto(java21),
  JavaSpec.corretto(java25)
)
// Run ldbcNative on ubuntu-24.04 (OpenSSL 3.0.13) to avoid the SIGSEGV caused by
// ubuntu-22.04's OpenSSL 3.0.2-0ubuntu1.25 creating threads before Scala Native initializes.
// See https://github.com/takapi327/ldbc/issues/765
ThisBuild / githubWorkflowOSes := Seq("ubuntu-22.04", "ubuntu-24.04")
ThisBuild / githubWorkflowBuildMatrixExclusions ++= Seq(
  MatrixExclude(Map("os" -> "ubuntu-24.04", "project" -> "ldbcJVM")),
  MatrixExclude(Map("os" -> "ubuntu-24.04", "project" -> "ldbcJS")),
  MatrixExclude(Map("os" -> "ubuntu-22.04", "project" -> "ldbcNative"))
)
ThisBuild / githubWorkflowBuildPreamble ++= List(dockerRun, brewUpdate, brewInstall)
ThisBuild / githubWorkflowAddedJobs ++= Seq(sbtScripted.value, sbtCoverageReport.value)
ThisBuild / githubWorkflowBuildPostamble += dockerStop
ThisBuild / githubWorkflowBuild ~= { steps =>
  steps.flatMap {
    case step if step.name.contains("Test") => Seq(testMySQL9, testMySQL8)
    case step                               => Seq(step)
  } :+ nativeChecks
}
ThisBuild / githubWorkflowTargetBranches        := Seq("**")
ThisBuild / githubWorkflowPublishTargetBranches := Seq(RefPredicate.StartsWith(Ref.Tag("v")))
ThisBuild / tlSitePublishBranch                 := None

lazy val sql = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .module("sql", "JDBC API wrapped project with Effect System")
  .settings(
    libraryDependencies += "org.scalameta" %%% "munit" % "1.2.4" % Test
  )
  .platformsSettings(JSPlatform, NativePlatform)(
    libraryDependencies ++= Seq(
      "io.github.cquiroz" %%% "scala-java-time" % "2.7.0"
    )
  )

lazy val effect = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .module("effect", "Effect type-class hierarchy (Async/Temporal/Concurrent) and concurrent primitives")
  .settings(
    libraryDependencies += "org.typelevel" %%% "munit-cats-effect" % "2.2.0" % Test
  )
  .jsSettings(
    Test / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule))
  )

lazy val telemetry = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .module(
    "telemetry",
    "DB-agnostic OpenTelemetry tracing/metrics SPI (Tracer/Span/Meter) over the ldbc.effect type classes"
  )
  .settings(
    libraryDependencies += "org.scalameta" %%% "munit" % "1.2.4" % Test
  )
  .jsSettings(
    Test / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule))
  )
  .dependsOn(sql, effect)

lazy val otel4s = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .module(
    "otel4s",
    "otel4s-backed adapter for the DB-agnostic ldbc.telemetry SPI (native TracerProvider/MeterProvider for cats-effect)"
  )
  .settings(
    libraryDependencies ++= Seq(
      "org.typelevel" %%% "otel4s-core-trace"   % "1.1.0",
      "org.typelevel" %%% "otel4s-core-metrics" % "1.1.0",
      "org.typelevel" %%% "cats-effect"         % "3.7.1"  % Test,
      "org.typelevel" %%% "otel4s-sdk-testkit"  % "0.19.1" % Test,
      "org.typelevel" %%% "munit-cats-effect"   % "2.2.0"  % Test
    )
  )
  .jsSettings(
    Test / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule))
  )
  .dependsOn(telemetry, catsEffect % Test)

lazy val zioTelemetry = crossProject(JVMPlatform)
  .crossType(CrossType.Pure)
  .withoutSuffixFor(JVMPlatform)
  .module(
    "zio-telemetry",
    "zio-telemetry (OpenTelemetry) adapter for the DB-agnostic ldbc.telemetry SPI — native TracerProvider[Task] (JVM only)"
  )
  .settings(
    libraryDependencies ++= Seq(
      "dev.zio"         %% "zio-opentelemetry"         % "3.1.19",
      "io.opentelemetry" % "opentelemetry-sdk"         % "1.53.0" % Test,
      "io.opentelemetry" % "opentelemetry-sdk-testing" % "1.53.0" % Test,
      "org.scalameta"   %% "munit"                     % "1.2.4"  % Test
    )
  )
  .dependsOn(telemetry, zio % Test)

lazy val fx = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Full)
  .module("fx", "Effect-agnostic core effect type (Fx); bridges to cats-effect / ZIO / Future")
  .settings(
    libraryDependencies += "org.scalameta" %%% "munit" % "1.2.4" % Test
  )
  .dependsOn(effect)

lazy val net = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Full)
  .module("net", "Non-blocking transport (IoEngine + Socket) over the ldbc.effect type classes")
  .settings(
    libraryDependencies += "org.scalameta" %%% "munit" % "1.2.4" % Test
  )
  .nativeSettings(Brew.nativeSettings)
  .dependsOn(effect, fx % "test->compile;test->test")

lazy val core = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .module("core", "Core project for ldbc")
  .settings(
    libraryDependencies ++= Seq(
      "org.typelevel" %%% "cats-free" % "2.13.0"
    )
  )
  .dependsOn(sql)

lazy val dsl = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .module("dsl", "Projects that provide a way to connect to the database")
  .settings(
    libraryDependencies ++= Seq(
      "org.typelevel" %%% "twiddles-core"     % "1.1.0",
      "org.typelevel" %%% "munit-cats-effect" % "2.2.1" % Test
    )
  )
  .dependsOn(core)

lazy val statement = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .module("statement", "Project for building type-safe statements")
  .dependsOn(dsl)
  .platformsEnablePlugins(JVMPlatform, JSPlatform, NativePlatform)(
    spray.boilerplate.BoilerplatePlugin
  )

lazy val queryBuilder = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .module("query-builder", "Project to build type-safe queries")
  .settings(
    libraryDependencies += "org.typelevel" %%% "cats-effect" % "3.7.1" % Test
  )
  .dependsOn(statement)

lazy val schema = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .module("schema", "Type safety schema construction project")
  .settings(Test / scalacOptions -= "-Werror")
  .dependsOn(statement)

lazy val codegen = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Full)
  .module("codegen", "Project to generate code from Sql")
  .settings(
    libraryDependencies ++= Seq(
      "org.scala-lang.modules" %%% "scala-parser-combinators" % "2.5.0",
      "io.circe"               %%% "circe-core"               % "0.14.17",
      "org.virtuslab"          %%% "scala-yaml"               % "0.3.3",
      "org.typelevel"          %%% "munit-cats-effect"        % "2.2.1" % Test
    )
  )
  .jvmSettings(
    libraryDependencies ++= Seq(
      "io.circe" %%% "circe-generic" % "0.14.17",
      "io.circe" %%% "circe-yaml"    % "0.16.1"
    )
  )
  .dependsOn(schema)

lazy val jdbcConnector = crossProject(JVMPlatform)
  .crossType(CrossType.Pure)
  .withoutSuffixFor(JVMPlatform)
  .in(file("modules/jdbc-connector"))
  .settings(
    name                                    := "jdbc-connector",
    description                             := "JDBC API wrapped project with Effect System.",
    libraryDependencies += "org.typelevel" %%% "cats-effect" % "3.7.1"
  )
  .defaultSettings
  .dependsOn(core)

lazy val authenticationPlugin = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Full)
  .module("authentication-plugin", "MySQL authentication plugin written in pure Scala3")
  .settings(
    libraryDependencies ++= Seq(
      "org.typelevel" %%% "cats-core"   % "2.13.0",
      "org.scodec"    %%% "scodec-bits" % "1.2.5"
    )
  )
  .jsSettings(
    Test / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule))
  )
  .nativeSettings(Brew.nativeSettings)

lazy val connector = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Full)
  .module("connector", "MySQL connector written in pure Scala3")
  .settings(
    scalacOptions += "-Ykind-projector:underscores",
    libraryDependencies ++= Seq(
      "co.fs2"        %%% "fs2-core"                            % "3.16.0",
      "co.fs2"        %%% "fs2-io"                              % "3.16.0",
      "org.scodec"    %%% "scodec-bits"                         % "1.2.5",
      "org.scodec"    %%% "scodec-core"                         % "2.3.3",
      "org.scodec"    %%% "scodec-cats"                         % "1.3.0",
      "org.typelevel" %%% "otel4s-core-trace"                   % "1.1.0",
      "org.typelevel" %%% "otel4s-core-metrics"                 % "1.1.0",
      "org.typelevel" %%% "otel4s-semconv"                      % "1.1.0",
      "org.typelevel" %%% "otel4s-semconv-experimental"         % "1.1.0",
      "org.typelevel" %%% "otel4s-semconv-metrics"              % "1.1.0",
      "org.typelevel" %%% "otel4s-semconv-metrics-experimental" % "1.1.0",
      "org.typelevel" %%% "twiddles-core"                       % "1.1.0",
      "org.typelevel" %%% "munit-cats-effect"                   % "2.2.1"  % Test,
      "org.typelevel" %%% "otel4s-sdk-testkit"                  % "0.19.4" % Test
    ),
    (Compile / sourceGenerators) += Def.task {
      Generator.version(
        version      = version.value,
        scalaVersion = scalaVersion.value,
        sbtVersion   = sbtVersion.value,
        dir          = (Compile / sourceManaged).value
      )
    }.taskValue
  )
  .jsSettings(
    Test / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule))
  )
  .nativeSettings(Brew.nativeSettings)
  .dependsOn(core, authenticationPlugin, catsEffect)

lazy val awsAuthenticationPlugin = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Full)
  .module("aws-authentication-plugin", "Project for the plugin used with Aurora IAM authentication")
  .settings(
    libraryDependencies ++= Seq(
      "co.fs2"            %%% "fs2-core"          % "3.16.0",
      "co.fs2"            %%% "fs2-io"            % "3.16.0",
      "io.github.cquiroz" %%% "scala-java-time"   % "2.7.0",
      "org.typelevel"     %%% "munit-cats-effect" % "2.2.1" % Test
    )
  )
  .jsSettings(
    Test / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule))
  )
  .nativeSettings(Brew.nativeSettings)
  .dependsOn(authenticationPlugin)

lazy val mysql = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Full)
  .module("mysql", "Effect-agnostic MySQL driver (CE-free) built on Fx / net / pool")
  .settings(
    scalacOptions += "-Ykind-projector:underscores",
    mimaBinaryIssueFilters ++= Seq(
      ProblemFilters.exclude[DirectMissingMethodProblem]("ldbc.mysql.net.packet.response.InitialPacket.this"),
      ProblemFilters.exclude[DirectMissingMethodProblem]("ldbc.mysql.net.packet.response.InitialPacket.copy"),
      ProblemFilters.exclude[DirectMissingMethodProblem]("ldbc.mysql.net.packet.response.InitialPacket.apply")
    ),
    libraryDependencies ++= Seq(
      "org.scodec"    %%% "scodec-bits"   % "1.2.5",
      "org.scodec"    %%% "scodec-core"   % "2.3.3",
      "org.typelevel" %%% "twiddles-core" % "1.1.0"
    ),
    (Compile / sourceGenerators) += Def.task {
      Generator.version(
        version      = version.value,
        scalaVersion = scalaVersion.value,
        sbtVersion   = sbtVersion.value,
        dir          = (Compile / sourceManaged).value
      )
    }.taskValue
  )
  .jsSettings(
    Test / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule))
  )
  .nativeSettings(Brew.nativeSettings)
  .dependsOn(net, telemetry, authenticationPlugin, core, fx % "test->compile;test->test")

lazy val pool = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Full)
  .module("pool", "Effect-agnostic connection pool over the ldbc.effect type classes")
  .dependsOn(sql, effect, telemetry, fx % "test->compile;test->test")

lazy val catsEffect = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .module("cats-effect", "Cats Effect boundary for ldbc (fs2 streaming and IO helpers over the shared DSL)")
  .settings(
    libraryDependencies ++= Seq(
      "org.typelevel" %%% "cats-effect"       % "3.7.1",
      "co.fs2"        %%% "fs2-core"          % "3.16.0",
      "org.typelevel" %%% "munit-cats-effect" % "2.2.0" % Test
    )
  )
  .dependsOn(dsl, effect)

lazy val future = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .module("future", "Future boundary for ldbc (bridges Fx to scala.concurrent.Future)")
  .settings(
    libraryDependencies += "org.scalameta" %%% "munit" % "1.2.4" % Test
  )
  .jsSettings(
    Test / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule))
  )
  .dependsOn(dsl, fx)

lazy val zio = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Pure)
  .module("zio", "ZIO boundary for ldbc (native Concurrent[Task] and ZStream over the ldbc.effect type classes)")
  .settings(
    libraryDependencies ++= Seq(
      "dev.zio"       %%% "zio"         % "2.1.26",
      "dev.zio"       %%% "zio-streams" % "2.1.26",
      "org.typelevel" %%% "cats-core"   % "2.13.0"
    )
  )
  .jsSettings(
    Test / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule))
  )
  .dependsOn(dsl, effect)

lazy val plugin = LepusSbtPluginProject("ldbc-plugin", "plugin")
  .settings(description := "Projects that provide sbt plug-ins")
  .settings(addSbtPlugin("com.github.sbt" % "sbt2-compat" % "0.2.0"))
  .settings(scalacOptions += "-Wconf:src=.*Settings\\.scala&msg=unused import:s")
  .settings((Compile / sourceGenerators) += Def.task {
    Generator.version(
      version      = version.value,
      scalaVersion = scalaVersion.value,
      sbtVersion   = sbtVersion.value,
      dir          = (Compile / sourceManaged).value
    )
  }.taskValue)

lazy val testkit = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Full)
  .module("testkit", "Core test utilities for ldbc users")
  .settings(
    libraryDependencies ++= Seq(
      "org.typelevel" %%% "munit-cats-effect" % "2.2.1" % Test
    )
  )
  .jsSettings(
    Test / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule))
  )
  .nativeSettings(Brew.nativeSettings)
  .dependsOn(core, effect, catsEffect % Test)

lazy val testkitMunit = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Full)
  .module("testkit-munit", "MUnit integration for ldbc-testkit")
  .settings(
    libraryDependencies ++= Seq(
      "org.typelevel" %%% "munit-cats-effect" % "2.2.1"
    )
  )
  .jsSettings(
    Test / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule))
  )
  .nativeSettings(Brew.nativeSettings)
  .dependsOn(testkit, catsEffect, dsl % Test, mysql % Test, connector % Test, zio % Test, future % Test)

lazy val zioInterop = crossProject(JVMPlatform, JSPlatform)
  .crossType(CrossType.Pure)
  .module("zio-interop", "Projects that provide a way to connect to the database for ZIO")
  .settings(
    libraryDependencies ++= Seq(
      "dev.zio" %%% "zio"              % "2.1.28",
      "dev.zio" %%% "zio-interop-cats" % "23.1.0.13",
      "dev.zio" %%% "zio-test"         % "2.1.28" % Test,
      "dev.zio" %%% "zio-test-sbt"     % "2.1.28" % Test
    )
  )
  .jsSettings(
    Test / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule))
  )
  .dependsOn(connector % "test->compile")

lazy val tests = crossProject(JVMPlatform, JSPlatform, NativePlatform)
  .crossType(CrossType.Full)
  .in(file("tests"))
  .settings(
    crossScalaVersions                      := Seq(scala3, scala39),
    name                                    := "tests",
    description                             := "Projects for testing",
    libraryDependencies += "org.typelevel" %%% "munit-cats-effect" % "2.2.1",
    Test / unmanagedSourceDirectories ++= {
      val sourceDir = (Test / sourceDirectory).value
      CrossVersion.partialVersion(scalaVersion.value) match {
        case Some((3, 7)) => Seq(sourceDir / "scala-3.7")
        case _            => Nil
      }
    }
  )
  .defaultSettings
  .jvmSettings(
    Test / fork := true,
    libraryDependencies ++= Seq(
      "com.mysql"       % "mysql-connector-j"  % "9.7.0"  % Test,
      "org.typelevel" %%% "otel4s-sdk-testkit" % "0.19.1" % Test
    )
  )
  .jvmConfigure(_ dependsOn jdbcConnector.jvm)
  .jvmConfigure(_ dependsOn otel4s.jvm % Test)
  .jsSettings(
    Test / scalaJSLinkerConfig ~= (_.withModuleKind(ModuleKind.CommonJSModule)),
    scalacOptions ++= {
      CrossVersion.partialVersion(scalaVersion.value) match {
        case Some((3, 7)) => Seq("-nowarn")
        case _            => Nil
      }
    }
  )
  .nativeSettings(Brew.nativeSettings)
  .dependsOn(connector, mysql, pool, queryBuilder, schema, catsEffect, future, zio, fx % "test->test")
  .enablePlugins(NoPublishPlugin)

lazy val benchmark = (project in file("benchmark"))
  .settings(description := "Projects for Benchmark Measurement")
  .settings(scalacOptions ++= additionalSettings)
  .settings(scalacOptions --= removeSettings)
  .settings(commonSettings)
  .settings(Compile / javacOptions ++= Seq("--release", java21))
  .settings(
    libraryDependencies ++= Seq(
      "org.scala-lang"     %% "scala3-compiler"   % scala3,
      "com.mysql"           % "mysql-connector-j" % "9.7.0",
      "org.typelevel"      %% "doobie-core"       % "1.0.0-RC13",
      "com.typesafe.slick" %% "slick"             % "3.6.1",
      "com.zaxxer"          % "HikariCP"          % "7.1.0",
      "dev.zio"            %% "zio"               % "2.1.26"
    )
  )
  .dependsOn(
    jdbcConnector.jvm,
    connector.jvm,
    queryBuilder.jvm,
    fx.jvm,
    mysql.jvm,
    catsEffect.jvm,
    future.jvm,
    zio.jvm
  )
  .enablePlugins(JmhPlugin, AutomateHeaderPlugin, NoPublishPlugin)

lazy val http4sExample = crossProject(JVMPlatform)
  .crossType(CrossType.Pure)
  .withoutSuffixFor(JVMPlatform)
  .example("http4s", "Http4s example project")
  .settings(
    libraryDependencies ++= Seq(
      "org.http4s"    %% "http4s-dsl"          % "0.23.39",
      "org.http4s"    %% "http4s-ember-server" % "0.23.39",
      "org.http4s"    %% "http4s-circe"        % "0.23.39",
      "ch.qos.logback" % "logback-classic"     % "1.6.10",
      "io.circe"      %% "circe-generic"       % "0.14.10"
    )
  )
  .dependsOn(mysql, catsEffect, schema)

lazy val hikariCPExample = crossProject(JVMPlatform)
  .crossType(CrossType.Pure)
  .withoutSuffixFor(JVMPlatform)
  .example("hikariCP", "HikariCP example project")
  .settings(
    libraryDependencies ++= Seq(
      "com.zaxxer" % "HikariCP"          % "7.1.0",
      "com.mysql"  % "mysql-connector-j" % "9.7.0"
    )
  )
  .dependsOn(jdbcConnector, dsl)

lazy val otelExample = crossProject(JVMPlatform)
  .crossType(CrossType.Pure)
  .withoutSuffixFor(JVMPlatform)
  .example("otel", "OpenTelemetry example project")
  .settings(
    libraryDependencies ++= Seq(
      "org.typelevel"   %% "otel4s-oteljava"                           % "1.1.0",
      "io.opentelemetry" % "opentelemetry-exporter-otlp"               % "1.67.0" % Runtime,
      "io.opentelemetry" % "opentelemetry-sdk-extension-autoconfigure" % "1.67.0" % Runtime
    )
  )
  .settings(
    javaOptions ++= Seq(
      "-Dotel.java.global-autoconfigure.enabled=true",
      "-Dotel.service.name=ldbc-otel-example",
      "-Dotel.metrics.exporter=none"
    )
  )
  .dependsOn(mysql, catsEffect, otel4s, dsl)

lazy val zioExample = crossProject(JVMPlatform)
  .crossType(CrossType.Pure)
  .withoutSuffixFor(JVMPlatform)
  .example("zio", "ZIO example project")
  .settings(
    libraryDependencies ++= Seq(
      "dev.zio" %% "zio-http" % "3.11.6"
    )
  )
  .dependsOn(mysql, pool, zio, dsl)

lazy val awsIamAuthExample = crossProject(JVMPlatform)
  .crossType(CrossType.Pure)
  .withoutSuffixFor(JVMPlatform)
  .example("aws-iam-auth", "Aws Iam Authentication example project")
  .settings(
    libraryDependencies ++= Seq(
      "org.http4s" %% "http4s-dsl"          % "0.23.39",
      "org.http4s" %% "http4s-ember-server" % "0.23.39",
      "org.http4s" %% "http4s-circe"        % "0.23.39",
      "io.circe"   %% "circe-generic"       % "0.14.10"
    )
  )
  .dependsOn(mysql, catsEffect, pool, awsAuthenticationPlugin, dsl)

lazy val testkitExample = crossProject(JVMPlatform)
  .crossType(CrossType.Pure)
  .withoutSuffixFor(JVMPlatform)
  .example("testkit", "ldbc-testkit usage example")
  .dependsOn(dsl, mysql, testkitMunit)

lazy val docs = (project in file("docs"))
  .settings(
    description              := "Documentation for ldbc",
    mdocIn                   := (Compile / sourceDirectory).value / "mdoc",
    tlSiteIsTypelevelProject := Some(TypelevelProject.Affiliate),
    mdocVariables ++= Map(
      "ORGANIZATION"  -> organization.value,
      "SCALA_VERSION" -> scalaVersion.value,
      "MYSQL_VERSION" -> "9.7.0"
    ),
    laikaTheme  := LaikaSettings.helium.value,
    laikaConfig := LaikaConfig.defaults.withRawContent,
    // Modify tlSite task to run the LLM docs script after the site is generated
    tlSite := {
      tlSite.value
      val log        = streams.value.log
      val scriptPath = baseDirectory.value.getParentFile / "script" / "build-llm-docs.sh"

      if (!scriptPath.exists) {
        log.warn(s"LLM docs script not found at: $scriptPath")
      } else {
        log.info(s"Running LLM docs script: $scriptPath")
        val exitCode = scala.sys.process.Process(scriptPath.toString).!
        if (exitCode != 0) {
          log.warn(s"LLM docs script exited with code: $exitCode")
        } else {
          log.success("LLM docs successfully generated")
        }
      }
    }
  )
  .settings(tlSitePublish ++= archiveSite.value)
  .settings(commonSettings)
  .settings(
    // Snippets import more than each one uses, and mdoc wraps them in code it never calls, so the
    // unused and value-discard warnings say nothing about the code a reader copies.
    scalacOptions ~= (_.filterNot(option => option.startsWith("-Wunused") || option == "-Wvalue-discard")),
    // Passing a value to `sql"..."` converts it to a parameter, which a reader's build only warns about.
    scalacOptions += "-language:implicitConversions",
    // Libraries the checked snippets use, so that mdoc can compile them.
    libraryDependencies ++= Seq(
      "org.http4s"    %% "http4s-dsl"          % "0.23.39",
      "org.http4s"    %% "http4s-ember-server" % "0.23.39",
      "org.http4s"    %% "http4s-circe"        % "0.23.39",
      "io.circe"      %% "circe-generic"       % "0.14.10",
      "org.typelevel" %% "otel4s-oteljava"     % "1.1.0",
      "com.mysql"      % "mysql-connector-j"   % "9.7.0"
    )
  )
  .dependsOn(
    jdbcConnector.jvm,
    mysql.jvm,
    catsEffect.jvm,
    pool.jvm,
    schema.jvm,
    queryBuilder.jvm,
    otel4s.jvm,
    awsAuthenticationPlugin.jvm,
    zio.jvm
  )
  .enablePlugins(AutomateHeaderPlugin, TypelevelSitePlugin, NoPublishPlugin)

lazy val mcpDocumentServer = crossProject(JSPlatform)
  .crossType(CrossType.Pure)
  .withoutSuffixFor(JSPlatform)
  .in(file("mcp/document-server"))
  .settings(
    name        := "mcp-ldbc-document-server",
    description := "Project for MCP document server for ldbc",
    run / fork  := false
  )
  .settings((Compile / sourceGenerators) += Def.task {
    Generator.version(
      version      = version.value,
      scalaVersion = scalaVersion.value,
      sbtVersion   = sbtVersion.value,
      dir          = (Compile / sourceManaged).value
    )
  }.taskValue)
  .settings(
    libraryDependencies += "io.github.takapi327" %%% "mcp-scala-server" % "0.1.0-alpha2"
  )
  .jsSettings(
    scalaJSUseMainModuleInitializer := true,
    scalaJSLinkerConfig ~= { config =>
      config
        .withModuleKind(ModuleKind.CommonJSModule)
        .withJSHeader(s"#!/usr/bin/env node\n${ config.jsHeader }")
    },
    Compile / mainClass := Some("ldbc.mcp.StdioServer")
  )
  .defaultSettings
  .enablePlugins(NoPublishPlugin)

lazy val examples = Seq(
  http4sExample,
  hikariCPExample,
  otelExample,
  zioExample,
  awsIamAuthExample,
  testkitExample
)

lazy val ldbc = tlCrossRootProject
  .settings(description := "Pure functional JDBC layer with Cats Effect 3 and Scala 3")
  .settings(commonSettings)
  .aggregate(
    sql,
    effect,
    telemetry,
    otel4s,
    zioTelemetry,
    core,
    fx,
    net,
    mysql,
    pool,
    connector,
    jdbcConnector,
    dsl,
    catsEffect,
    future,
    zio,
    statement,
    queryBuilder,
    schema,
    codegen,
    testkit,
    testkitMunit,
    zioInterop,
    authenticationPlugin,
    awsAuthenticationPlugin,
    plugin,
    tests,
    docs,
    benchmark,
    mcpDocumentServer
  )
  .aggregate(examples *)
  .enablePlugins(NoPublishPlugin)
