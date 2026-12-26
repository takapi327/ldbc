{%
  laika.title = マイグレーションノート
  laika.metadata.language = ja
%}

# マイグレーションノート (0.8.xから0.9.xへの移行)

0.9.x は ldbc をエフェクト非依存（tagless-final）へと再構築したメジャーな変更です。0.8.x までのドライバ（`ldbc-connector`）は Cats Effect 3（`IO`）を前提に実装されていましたが、0.9.x では ldbc 独自のエフェクト型クラス階層（`Async ⊂ Temporal ⊂ Concurrent`）を新設し、その上にドライバ・ネットワーク層・コネクションプールを構築しました。これにより **Cats Effect（`IO`）/ ZIO（`Task`）/ `scala.concurrent.Future`** をそれぞれネイティブに動かせるようになります。あわせて、外部のエフェクトライブラリに依存しない軽量なエフェクト型 `Fx` も 0.9.x で新設し（`ldbc-fx`）、`Future` バックエンドおよび単体利用に用いています。

> **重要**: 既存の `ldbc-connector`（Cats Effect ベースの MySQL コネクター）と `ldbc-zio-interop` は**非推奨（廃止予定）**です。既存のコードが動き続けるよう 0.9.x でも公開しますが、将来のバージョンで削除します。0.9.x では、その後継として **エフェクト非依存の新ドライバ `ldbc-mysql`** と、各エフェクト向けのブリッジ（`ldbc-cats-effect` / `ldbc-zio` / `ldbc-future`）を追加しています。
>
> ただし、エフェクト非依存化にともない**共有モジュール（`ldbc-sql` / `ldbc-core` / `ldbc-dsl`）には破壊的変更があります**。`ldbc-connector` を使い続ける場合でも、接続の取得（`getConnection`）や `Sync[DBIO]` に該当する箇所は書き換えが必要です（ストリーミングは `import ldbc.connector.*` があればそのまま動きます）。詳細は下記の「破壊的変更」を参照してください。
>
> 新規プロジェクトでは `ldbc-connector` / `ldbc-zio-interop` ではなく `ldbc-mysql`（とエフェクトに応じたブリッジ）を使ってください。既存プロジェクトも、非推奨のモジュールが削除される前に `ldbc-mysql` への移行を計画してください。

## パッケージ

**既存パッケージ（0.8.x から継続）**

| Module / Platform                | JVM | Scala Native | Scala.js | Scaladoc                                                                                                                                                              |
|----------------------------------|:---:|:------------:|:--------:|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `ldbc-sql`                       |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-sql_3)                       |
| `ldbc-core`                      |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-core_3)                      |
| `ldbc-connector` *(legacy)*      |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-connector_3)                 |
| `jdbc-connector`                 |  ✅  |      ❌       |    ❌     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/jdbc-connector_3)                 |
| `ldbc-dsl`                       |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-dsl_3)                       |
| `ldbc-statement`                 |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-statement_3)                 |
| `ldbc-query-builder`             |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-query-builder_3)             |
| `ldbc-schema`                    |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-schema_3)                    |
| `ldbc-codegen`                   |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-codegen_3)                   |
| `ldbc-plugin`                    |  ✅  |      ❌       |    ❌     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-plugin_2.12_1.0)             |
| `ldbc-testkit`                   |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-testkit_3)                   |
| `ldbc-testkit-munit`             |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-testkit-munit_3)             |
| `ldbc-zio-interop` *(legacy)*    |  ✅  |      ❌       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-zio-interop_3)               |
| `ldbc-authentication-plugin`     |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-authentication-plugin_3)     |
| `ldbc-aws-authentication-plugin` |  ✅  |      ✅       |    ✅     | [![Scaladoc](https://img.shields.io/badge/javadoc-0.9.0-brightgreen.svg?label=Scaladoc)](https://javadoc.io/doc/io.github.takapi327/ldbc-aws-authentication-plugin_3) |

**0.9.x で新規追加されたパッケージ**

| Module / Platform            | JVM | Scala Native | Scala.js | 概要                                                                                     |
|------------------------------|:---:|:------------:|:--------:|------------------------------------------------------------------------------------------|
| `ldbc-effect`                |  ✅  |      ✅       |    ✅     | エフェクト型クラス階層（`Async` / `Temporal` / `Concurrent`）と並行プリミティブ（Ref / Deferred / Semaphore / Resource） |
| `ldbc-fx`                    |  ✅  |      ✅       |    ✅     | 0.9.x で新設した軽量エフェクト型 `Fx`。`Future` バックエンドおよび単体利用向けの `Concurrent[Fx]` インスタンス |
| `ldbc-net`                   |  ✅  |      ✅       |    ✅     | エフェクト非依存の非ブロッキング transport（IoEngine + `Socket[F]`）                                    |
| `ldbc-pool`                  |  ✅  |      ✅       |    ✅     | エフェクト非依存のコネクションプール（`F: Concurrent`）                                                 |
| `ldbc-mysql`                 |  ✅  |      ✅       |    ✅     | **エフェクト非依存の MySQL ドライバ**（Cats Effect 非依存。`ldbc-connector` の後継）                    |
| `ldbc-telemetry`             |  ✅  |      ✅       |    ✅     | DB 非依存の OpenTelemetry トレーシング / メトリクス SPI（Tracer / Span / Meter）                        |
| `ldbc-otel4s`                |  ✅  |      ✅       |    ✅     | `ldbc-telemetry` SPI の otel4s バックエンド実装（Cats Effect 向け）                                    |
| `ldbc-zio-telemetry`         |  ✅  |      ❌       |    ❌     | `ldbc-telemetry` SPI の zio-telemetry バックエンド実装（JVM のみ）                                     |
| `ldbc-cats-effect`           |  ✅  |      ✅       |    ✅     | Cats Effect（`IO`）ブリッジ。fs2 ストリーミングと `Connector[IO]`                                      |
| `ldbc-future`                |  ✅  |      ✅       |    ✅     | `scala.concurrent.Future` ブリッジ（内部で `Fx` をバックエンドに使用）                                  |
| `ldbc-zio`                   |  ✅  |      ✅       |    ✅     | ZIO（`Task`）ブリッジ。ZStream ストリーミングと `Connector[Task]`                                      |

## 🎯 主要な変更点

### 1. エフェクト非依存（tagless-final）化

0.9.x の中心となる変更です。0.8.x までのドライバ（`ldbc-connector`）は Cats Effect 3（`IO`）を前提に実装されていました。0.9.x では、ldbc 独自のエフェクト型クラス階層を新設し、その上にドライバ・ネットワーク層・プールを構築しています。

```
Async ⊂ Temporal ⊂ Concurrent   (ldbc-effect)
```

- **`Concurrent` を持つエフェクトはネイティブに動く**: `IO` / `Task` / `Fx` それぞれに `Concurrent[F]` インスタンスを提供し、エフェクト間の変換・ブリッジ層を挟まずに実行します。
- **`Future` は `Concurrent` を満たせない**ため、内部で `Fx` をバックエンドに使い、結果を 1 回だけ `Future` に変換します（`ldbc-future`）。
- Cats Effect 非依存を実現しています。ドライバ本体（`ldbc-mysql` / `ldbc-net` / `ldbc-pool`）は `ldbc.effect` の型クラスのみを参照し、cats-effect には依存しません。

ユーザーから見た主な違いは「**どのエフェクトを使うかで、依存するモジュールと `Connector` の入手経路が変わる**」ことです。

### 2. 新しいコネクター構成（per-effect ブリッジ）

エフェクト非依存ドライバ `ldbc-mysql` は、単体では特定のエフェクトに縛られません。実際にクエリを実行する `Connector[F]` は、使用するエフェクトに対応するブリッジモジュールから取得します。

| エフェクト                     | 依存モジュール                          | `Connector` の入手元                 |
|-------------------------------|-----------------------------------------|--------------------------------------|
| Cats Effect（`IO`）           | `ldbc-mysql` + `ldbc-cats-effect`       | `ldbc.catseffect.Connector`          |
| ZIO（`Task`）                 | `ldbc-mysql` + `ldbc-zio`               | `ldbc.zio.Connector`                 |
| `scala.concurrent.Future`     | `ldbc-mysql` + `ldbc-future`            | `ldbc.future.Connector`              |

いずれのブリッジも、`ldbc-connector` と同じ `fromConnection` / `fromDataSource` を提供します（`fromConfig` は各 `MySQLDataSource` 側に用意されています）。戻り値はいずれも共通の基底型 `ldbc.Connector[F]` です。

**Cats Effect（`IO`）の例:**

```scala mdoc:silent:nest
import cats.effect.IO

import ldbc.dsl.*
import ldbc.mysql.MySQLDataSource
import ldbc.net.SSL
import ldbc.catseffect.{ *, given }

val datasource = MySQLDataSource
  .build[IO]("127.0.0.1", 3306, "user")
  .setPassword("password")
  .setDatabase("world")
  .setSSL(SSL.Trusted)

val connector = Connector.fromDataSource(datasource)

sql"SELECT name FROM city LIMIT 1".query[String].to[Option].readOnly(connector)
```

**ZIO（`Task`）の例:**

```scala mdoc:silent:nest
import zio.Task

import ldbc.dsl.*
import ldbc.mysql.MySQLDataSource
import ldbc.net.SSL
import ldbc.zio.Connector
import ldbc.zio.given

val datasource = MySQLDataSource
  .build[Task]("127.0.0.1", 3306, "user")
  .setPassword("password")
  .setDatabase("world")
  .setSSL(SSL.Trusted)

val connector = Connector.fromDataSource(datasource)
```

> **`ldbc-connector` から移行しない場合**: これまで通り `import ldbc.connector.*` の `MySQLDataSource` / `Connector.fromDataSource` を使い続けられます。DSL（`ldbc-dsl`）やスキーマ（`ldbc-schema`）などクエリ組み立て側の API は共通で、`Connector[F]` を差し替えるだけで両者を切り替えられます。

### 3. ストリーミングはエフェクトごとにネイティブ

クエリ結果のストリーミングを、各エフェクトのネイティブなストリーム型で提供します。

- Cats Effect（`IO`）: `fs2.Stream`（`ldbc-cats-effect`）
- ZIO（`Task`）: `zio.stream.ZStream`（`ldbc-zio`）

これにともない、`ldbc-dsl` は fs2 への依存をやめ、`Query#stream` を削除しました。**`ldbc-connector` を使い続ける場合は、`import ldbc.connector.*` があればそのまま `query.stream` が使えます**（`ldbc-connector` が `ldbc-cats-effect` に依存し、`stream` を re-export しているため）。`ldbc-mysql` を使う場合のみ `ldbc-cats-effect` の追加が必要です。詳細は「破壊的変更」の 2 を参照してください。

### 4. テレメトリのバックエンドを分離

トレーシング / メトリクスの SPI を DB 非依存の `ldbc-telemetry` に切り出し、実バックエンドを別モジュールにしました。

- `ldbc-otel4s`: otel4s バックエンド（Cats Effect 向け。span がエフェクト `F` 上でネイティブに動くため往復オーバーヘッドがない）
- `ldbc-zio-telemetry`: zio-telemetry バックエンド（JVM のみ）

既定では no-op（何も出力しない）で、テレメトリを使う場合にのみ対応するバックエンドモジュールを追加します。`ldbc-connector` のテレメトリ（otel4s ベース）は従来通りです。

## 破壊的変更

0.9.x は新しいモジュールを追加するリリースですが、**エフェクト非依存化にともなって共有モジュール（`ldbc-sql` / `ldbc-core` / `ldbc-dsl`）に破壊的変更があります**。`ldbc-connector` / `jdbc-connector` をそのまま使い続ける場合でも、以下に該当するコードは書き換えが必要です。

一方、**クエリの組み立て側の API は 0.8.x と同じ**です。`sql"..."` 補間子、`query` / `to[List]` / `unsafe` / `option` / `nel`、`readOnly` / `commit` / `transaction` / `rollback`、クエリビルダー（`ldbc-query-builder`）、スキーマ定義（`ldbc-schema`）、コード生成（`ldbc-codegen`）に変更はありません。

| # | 変更 | 影響を受けるのは |
|---|------|-----------------|
| 1 | `DataSource` の移動と `getConnection` の戻り値変更 | `getConnection` を直接呼んでいるコード / `DataSource` を自作しているコード |
| 2 | `Query#stream` が `ldbc-cats-effect` へ移動 | fs2 ストリーミングを使っているコード（`ldbc-connector` 利用時は影響なし） |
| 3 | `Sync[DBIO]` が `MonadError[DBIO, Throwable]` に | `DBIO` に `Sync` を要求しているコード |
| 4 | Free 代数から cats-effect 由来の操作を削除 | 独自の解釈器（`Visitor`）を実装しているコード |
| 5 | 推移的依存の変更 | `ldbc-dsl` / `ldbc-core` 経由で fs2 / cats-effect を得ていたコード |
| 6 | 読み取り中に閉じられた接続は `EofException` になる | 接続が閉じたことを `SQLTimeoutException` で見分けていたコード（`ldbc-mysql`） |
| 7 | サーバーが返す `08xxx` のエラーは一時的なエラーではなくなった | サーバーが返したエラーを `SQLTransientConnectionException` で受けていたコード（`ldbc-mysql`） |
| 8 | `execute` は最初の結果が結果セットかどうかを返す | `execute()` の戻り値を「行があったか」として使っていたコード |
| 9 | Scala.js で書き込みの失敗を報告する | 書き込みの失敗が成功に見えることに頼っていた Scala.js のコード（`ldbc-net`） |
| 10 | `ldbc-testkit` があらゆる `DataSource` とエフェクトに対応 | `RollbackHandler` を直接呼ぶコード／`ldbc-testkit` が `ldbc-connector` を持ち込むことに頼っていたビルド |

### 1. `DataSource` が `ldbc.sql` へ移動し、`getConnection` の戻り値が変わりました

| | 0.8.x | 0.9.0 |
|---|---|---|
| 型 | `ldbc.DataSource` | `ldbc.sql.DataSource` |
| `getConnection` | `Resource[F, Connection[F]]` | `F[(Connection[F], F[Unit])]`（allocated 形） |

`ldbc.DataSource` は削除され、`ldbc.sql.DataSource` になりました。`import ldbc.connector.*` / `import jdbc.connector.*` を使っている場合は、それぞれのパッケージオブジェクトが `ldbc.sql.DataSource` を re-export するため型名の解決は変わりません。`import ldbc.DataSource` と直接書いていた場合は import の変更が必要です。

`getConnection` は `Resource` ではなく、**コネクションと解放処理の組**を返すようになりました。`Resource` はエフェクトごとに別の型（`cats.effect.Resource` / ZIO の `Scope` / `ldbc.effect.Resource`）であり、シグネチャに出すと `DataSource` が特定のエフェクトに固定されてしまうためです。この形にしたことで、Cats Effect / ZIO / Fx / Future のすべてが同じ `DataSource[F]` を共有できます。

**移行前:**

```scala
datasource.getConnection.use { conn =>
  conn.setCatalog("world") *> conn.getCatalog()
}
```

**移行後（`ldbc-connector`）:** `use` 拡張メソッドを import します。bracket で実装されているため、成功・失敗・キャンセルのいずれでも解放が走ります。

```scala
import ldbc.connector.syntax.*

datasource.use { conn =>
  conn.setCatalog("world") *> conn.getCatalog()
}
```

エフェクト非依存ドライバ（`ldbc-mysql`）を使う場合は `import ldbc.mysql.syntax.*`（または `import ldbc.pool.*`）で同等の `use` が入ります。

**`Resource` として扱いたい場合**、あるいは `jdbc-connector` 単体を使っていて `ldbc.connector.syntax` が使えない場合は、次のように組み立てます。

```scala
val connection: Resource[F, Connection[F]] =
  Resource.make(datasource.getConnection)(_._2).map(_._1)
```

**`DataSource` を自作している場合**は `getConnection` の実装を修正してください。既存の `Resource` ベースの実装は `.allocated` を付けるだけで移行できます。

```scala
// 移行前
override def getConnection: Resource[F, Connection[F]] =
  Resource.fromAutoCloseable(...).map(ConnectionImpl(_))

// 移行後
override def getConnection: F[(Connection[F], F[Unit])] =
  Resource.fromAutoCloseable(...).map(ConnectionImpl(_)).allocated
```

### 2. `Query#stream` が `ldbc-dsl` から `ldbc-cats-effect` へ移りました

`ldbc-dsl` は fs2 への依存をやめ、`Query` から `stream` / `stream(fetchSize)` を削除しました。fs2 ストリーミングは `ldbc-cats-effect` の拡張メソッドとして提供されます。**必要な対応は、どちらのドライバを使うかで変わります。**

#### `ldbc-connector`（従来のドライバ）を使う場合

**依存の追加は不要です。** `ldbc-connector` が `ldbc-cats-effect` に依存し、`ldbc.connector` パッケージオブジェクトが `stream` と `syncDBIO` を re-export しているため、`import ldbc.connector.*` があれば `query.stream` はそのまま使えます。

```scala
import ldbc.dsl.*
import ldbc.connector.*

sql"SELECT name FROM city".query[String].stream(100)
```

`ldbc.connector` を wildcard で import せず `ldbc.connector.MySQLDataSource` のように修飾して使っていた場合のみ、`import ldbc.connector.*` を追加してください。0.8.x では `import ldbc.dsl.*` から `stream` が入っていたためです。

@:callout(warning)

`ldbc-connector` を使う場合、**`import ldbc.connector.*` と `import ldbc.catseffect.*` を同一ファイルで併用できません**。`stream` / `syncDBIO` / `Connector` が両方から入り、いずれも曖昧参照になります。どちらか一方に統一するか、必要なものだけを個別に import してください。

@:@

#### `ldbc-mysql`（エフェクト非依存ドライバ）を使う場合

`ldbc-cats-effect` の追加と `import ldbc.catseffect.{ *, given }` が必要です。`given` は、ドライバーが動くための `Concurrent[IO]` を読み込みます。Scala 3 では、ワイルドカードの import に `given` は含まれません。

```scala
libraryDependencies += "io.github.takapi327" %%% "ldbc-cats-effect" % "0.9.0"
```

**移行前:**

```scala
import ldbc.dsl.*

sql"SELECT name FROM city".query[String].stream(100)
```

**移行後:**

```scala mdoc:compile-only
import ldbc.dsl.*
import ldbc.catseffect.{ *, given }

sql"SELECT name FROM city".query[String].stream(100)
```

ZIO で `ZStream` を使う場合は `ldbc-zio` を追加し、`query.stream(connector)` を呼びます（`ZStream` は常に ZIO 上の型のため、`DBIO` の上には構築できず、コネクターを引数に取る形になっています）。

### 3. `Sync[DBIO]` が `MonadError[DBIO, Throwable]` になりました

`ldbc-dsl` は cats-effect への依存をやめ、`DBIO` に与えるインスタンスを変更しました。`import ldbc.dsl.*` で暗黙に入ってくるインスタンスも変わります。

| | 0.8.x | 0.9.0 |
|---|---|---|
| `import ldbc.dsl.*` が提供 | `implicit val syncDBIO: Sync[DBIO]` | `implicit val monadErrorDBIO: MonadError[DBIO, Throwable]` |
| `Sync[DBIO]` が必要な場合 | `ldbc.dsl.DBIO.syncDBIO` | `ldbc.catseffect.syncDBIO`（`ldbc-cats-effect`） |

`DBIO` に対して `raiseError` / `handleErrorWith` / `attempt` / `onError` といった cats のエラー処理コンビネータを使っているだけであれば、書き換えは不要です。`Sync[DBIO]` を明示的に要求している箇所（fs2 と組み合わせる場合など）では `import ldbc.catseffect.*` を追加してください。

なお `ldbc.catseffect.syncDBIO` の `rootCancelScope` は `Uncancelable` です。`DBIO` は Free プログラムであり本物のキャンセルを表現できないため、`MonadCancel` 系の操作はキャンセル不可の恒等として振る舞います。

### 4. `DBIO` / Free 代数から cats-effect 由来の操作を削除しました

`ConnectionOp` / `StatementOp` / `PreparedStatementOp` から次を削除しました。

- `Monotonic` / `Realtime`（および `ConnectionIO.monotonic` / `realtime` などのコンストラクタ）
- `ForceR` / `Uncancelable` / `Poll1` / `Canceled` / `OnCancel`（および `capturePoll`）
- `PreparedStatementIO` の `given Sync[PreparedStatementIO]`
- `Suspend(hint: Sync.Type, thunk)`。`ConnectionOp` にのみ `Sync.Type` を取らない `Suspend(thunk)` が残り、`StatementOp` / `PreparedStatementOp` からは削除されました

あわせて `ResultSetOp.Visitor` に `drainRows` が追加されました（メモリ上に確定済みの結果セットを 1 つのエフェクトの中で一括デコードするための操作です）。

`KleisliInterpreter` の型制約は `Sync[F]` から `MonadError[F, Throwable]` に緩和されています。`Sync[F]` は `MonadError[F, Throwable]` を満たすため、`KleisliInterpreter` を使う側の変更は不要です。

**影響**: `ConnectionIO.monotonic` などを直接呼んでいるコード、および `ConnectionOp.Visitor` / `StatementOp.Visitor` / `PreparedStatementOp.Visitor` / `ResultSetOp.Visitor` を自前で実装している（独自の解釈器を書いている）コードはコンパイルエラーになります。通常の DSL 利用では影響ありません。

### 5. 推移的依存の変更

| モジュール | 0.8.x | 0.9.0 |
|-----------|-------|-------|
| `ldbc-core` | `cats-free` + `cats-effect` | `cats-free` のみ |
| `ldbc-dsl` | `twiddles-core` + `fs2-core` | `twiddles-core` のみ |

`ldbc-dsl` / `ldbc-core` 経由で cats-effect や fs2 がクラスパスに入ることを当てにしていた場合は、明示的に依存を追加するか、`ldbc-cats-effect` を追加してください。`ldbc-connector` は従来どおり cats-effect / fs2 に依存しており、0.9.x では新たに `ldbc-cats-effect` にも依存します。そのため `ldbc-connector` を使っている場合、クラスパス上で不足するものはありません。

### 6. 読み取り中に閉じられた接続は `EofException` になりました

パケットを読み終える前にサーバーが接続を閉じると、`ldbc-mysql` は `ldbc.mysql.exception.EofException`（`ldbc.sql.SQLException` の一種）を投げます。タイムアウトと見分けられるようにするためです。`ldbc-connector` は、同じ状況を `SQLTimeoutException` として報告していました。接続が閉じたことを `SQLTimeoutException` で見分けていたコードは、`EofException`（または `SQLException`）で受けるように変えてください。

### 7. サーバーが返す `08xxx` のエラーは一時的なエラーではなくなりました

サーバーが SQLSTATE のクラス `08`（接続の例外）で返すエラーは、JDBC と MySQL Connector/J と同じく `SQLNonTransientConnectionException` になりました。以前は `08000` が `SQLTransientConnectionException` になっていました。ソケットの切断など、クライアント側で検出した接続の失敗は、引き続き `SQLTransientConnectionException` です。「別の接続で再試行すれば成功しうる」失敗は、一時的なエラーの側に残ります。

### 8. `execute` は最初の結果が結果セットかどうかを返すようになりました

`Statement.execute(sql)` と `PreparedStatement.execute()` は、JDBC の定義どおり、最初の結果が結果セットのときにだけ `true` を返すようになりました。以前は結果セットに行があるかどうかを返していて、応答の読み方も SQL の先頭の語で決めていたため、`CALL` を更新として読んでいました。結果の種類は、`ldbc-mysql` と `ldbc-connector` のどちらでも、サーバーの応答から判断するようになりました。

### 9. Scala.js で書き込みの失敗を報告するようになりました

Scala.js では、Node.js が失敗として報告した書き込みを、成功として扱っていました。`ldbc-net` はこのエラーを投げるようになったので、失敗は後の読み取りではなく、書き込みの時点で表に出ます。

### 10. `ldbc-testkit` があらゆる `DataSource` とエフェクトに対応しました

`ldbc-testkit` と `ldbc-testkit-munit` は `ldbc-connector` に依存しなくなりました。任意の `ldbc.sql.DataSource[F]` を受け取るので、`ldbc-mysql` と `ldbc-connector` のどちらもテストでき、`ldbc.effect.Async` のインスタンスがあるどのエフェクトでも使えます。

- **ドライバは自分で追加してください。** これまでは `ldbc-testkit` が `ldbc-connector` を持ち込んでいました。テストの依存に `ldbc-mysql`（または `ldbc-connector`）を追加してください。
- **`LdbcSuite#dataSource` は `DataSource[IO]` になりました。** どちらのドライバの `MySQLDataSource[IO, Unit]` で override しても、そのままコンパイルできます。
- **`RollbackHandler.resource` は `cats.effect.Resource` ではなく `ldbc.effect.Resource` を返し**、`ldbc.effect.Async[F]` のインスタンスを必要とします（`IO` なら `import ldbc.catseffect.given`）。これまでどおり `.use` で使うか、`ldbc.catseffect.toIOResource` で変換してください。`IO`・`Task`・`Fx` 以外のエフェクト（任意の `F[_]: cats.effect.Async`）には対応しなくなりました。
- **`IO` 以外のエフェクトでは**、新しい `LdbcFunSuite[F]` を継承し、MUnit に `F` の値の実行方法を教える `unsafeToFuture` を実装します。`RollbackHandler.connection` はロールバックされる接続そのものを返すので、`ldbc.future.Connector.fromConnection` のようなブリッジのコネクタを自分で組み立てられます。

### `ldbc-mysql` の `Parameter` はエフェクト非依存ドライバ向けの新実装

`ldbc.mysql.data.Parameter` は、`ldbc-connector` の `Parameter`（0.8.0 で `sealed trait` 化・`sql` 削除済み）と同じ設計です。文字列の SQL リテラル化は `ldbc.mysql.data.QueryRenderer` を通してのみ行われ、`Parameter` 自身は sql_mode 非依存の `toString`（診断用）しか公開しません。これは新モジュール `ldbc-mysql` の内部 API であり、通常のユーザーコードには影響しません。

### 依存ライブラリ

`ldbc-mysql` 系のエフェクトブリッジを使う場合、追加で以下が必要になります。

| エフェクト | 追加で必要な主な依存 |
|-----------|--------------------|
| Cats Effect | `cats-effect` / `fs2`（`ldbc-cats-effect` が推移的に導入） |
| ZIO | `zio` / `zio-streams`（`ldbc-zio` が推移的に導入） |

### 変更がないもの

| | 0.8.x | 0.9.0 |
|---|---|---|
| Java バージョン | 17、21、25 | 変更なし |
| Scala バージョン | 3.3.x / 3.8.x | 3.3.x / 3.9.x |

## 振る舞いの変更と新しい設定

コードの書き換えは要りませんが、見える振る舞いが変わるものや、新しく加わった設定です。

**接続**

- **ログインタイムアウト**: `MySQLConfig` / `MySQLDataSource` / `Connection` に `loginTimeout`（`setLoginTimeout`）を追加しました。TCP の接続ができたあとのハンドシェイク（サーバーの greeting、TLS、認証）にかかる時間を区切ります。MySQL Connector/J と同じく、既定では無制限です。`readTimeout` は、greeting を待つ時間にも効くようになりました。`ldbc-connector` にも同じ設定があります。
- **`DataSource#withLoginTimeout`**: `ldbc.sql.DataSource` の SPI に、`withConnectTimeout` と並んで `withLoginTimeout` を追加しました。プールはこれを呼んで、自分が待つのをあきらめた接続の試行も、きちんと終わるようにします。ハンドシェイクを区切れない実装は、何もせずそのまま返す既定の実装のままでかまいません。
- **古いサーバーやプロキシ**: サーバーが示した能力だけを要求するようになりました。そのため、`CLIENT_DEPRECATE_EOF` に対応しないサーバーやプロキシ（MySQL 5.7.5 より前）や、`CLIENT_QUERY_ATTRIBUTES` に対応しないもの（MySQL 8.0.23 より前）でも、サーバー側プリペアドを含めて正しく読めます。

**ステートメントと結果**

- **複数の結果**: `CALL` が返す結果セットのように、2 つ目以降の結果を保持し、MySQL Connector/J と同じく `getMoreResults` / `getResultSet` / `getUpdateCount` で取り出せるようになりました。`CallableStatement` が最初の結果セットを 2 回返すこともなくなりました。
- **`CallableStatement` のバッチ**: `CALL` で `addBatch` / `executeBatch` が使えるようになりました。Connector/J と同じく、OUT パラメーターを登録しているときはバッチを拒否します。
- **メタデータ**: 更新できる結果セットは実装していないので、`supportsResultSetConcurrency` は `CONCUR_UPDATABLE` に `false` を返します。`getColumnDisplaySize` / `getPrecision` は列の長さを返すようになりました（以前はプロトコルの固定の値を返していました）。`AUTO_INCREMENT` などの列のフラグも、すべて読み取るようになりました。

**Cats Effect の import**

- `ldbc-mysql` では `import ldbc.catseffect.{ *, given }` と書いてください。ドライバが動くための `Concurrent[IO]` は `given` で定義されていて、ワイルドカードの import では読み込まれません。

**コネクションプール**

- `connectionTimeout` が接続の確立にも効くようになったこと、新しい `PoolStatus.creating`、取得を待つ時間の中での再試行、連続した失敗を数えるサーキットブレーカーについては、[コネクションプール](reference/Pooling.md)を参照してください。

## 移行ガイド

### そのまま `ldbc-connector` を使い続ける

`ldbc-connector` の `MySQLDataSource` / `Connector` / プーリングの API は 0.8.x と同じです。まずバージョンを上げます。

```scala
libraryDependencies += "io.github.takapi327" %%% "ldbc-dsl"       % "0.9.0"
libraryDependencies += "io.github.takapi327" %%% "ldbc-connector" % "0.9.0"
```

そのうえで、「破壊的変更」のうち次の 3 点に該当する箇所を書き換えます。多くのプロジェクトではこれで移行が完了します。

1. `datasource.getConnection.use { ... }` → `import ldbc.connector.syntax.*` を追加して `datasource.use { ... }`
2. `query.stream` を使っている → `ldbc-connector` なら `import ldbc.connector.*` があればそのまま。`ldbc-mysql` なら `ldbc-cats-effect` を依存に追加し `import ldbc.catseffect.*`
3. `Sync[DBIO]` を要求している → 同じく `import ldbc.catseffect.*`

```scala
// 2 / 3 に該当する場合
libraryDependencies += "io.github.takapi327" %%% "ldbc-cats-effect" % "0.9.0"
```

### エフェクト非依存ドライバ（`ldbc-mysql`）へ移行する

使用するエフェクトに応じて、`ldbc-mysql` とブリッジモジュールを追加します。

**Cats Effect（`IO`）:**

```scala
libraryDependencies += "io.github.takapi327" %%% "ldbc-dsl"         % "0.9.0"
libraryDependencies += "io.github.takapi327" %%% "ldbc-mysql"       % "0.9.0"
libraryDependencies += "io.github.takapi327" %%% "ldbc-cats-effect" % "0.9.0"
```

**ZIO（`Task`）:**

```scala
libraryDependencies += "io.github.takapi327" %%% "ldbc-dsl"   % "0.9.0"
libraryDependencies += "io.github.takapi327" %%% "ldbc-mysql" % "0.9.0"
libraryDependencies += "io.github.takapi327" %%% "ldbc-zio"   % "0.9.0"
```

**`scala.concurrent.Future`:**

```scala
libraryDependencies += "io.github.takapi327" %%% "ldbc-dsl"    % "0.9.0"
libraryDependencies += "io.github.takapi327" %%% "ldbc-mysql"  % "0.9.0"
libraryDependencies += "io.github.takapi327" %%% "ldbc-future" % "0.9.0"
```

コード側は、`import ldbc.connector.*` を対応するブリッジ（`ldbc.catseffect.Connector` / `ldbc.zio.Connector` / `ldbc.future.Connector`）と `ldbc.mysql.MySQLDataSource` に置き換えます。クエリの組み立て（`sql"..."` / `query` / `readOnly` / `commit` など）は共通のため変更不要です。

#### `ldbc-connector` からの API の対応

`MySQLDataSource` / `MySQLConfig` の大半は同じ名前のまま使えます（`build`、`fromConfig`、`setHost` 〜 `setUseServerPrepStmts`、`setPlugins`、`withBefore` / `withAfter` など）。違うのは次のものです。

**プーリング**は、ドライバから独立したモジュール `ldbc-pool`（`"io.github.takapi327" %%% "ldbc-pool" % "0.9.0"`）に移りました。プールの設定は `MySQLConfig` には含まれず、`ldbc.pool.ConnectionPoolConfig` のフィールドになります。プールは `MySQLDataSource` の上に組み立てます。

| `ldbc-connector` | `ldbc-mysql` + `ldbc-pool` |
|---|---|
| `MySQLDataSource.pooling[F](config, metricsTracker, plugins)` | `PooledDataSource.fromDataSource[F](poolConfig, MySQLDataSource.fromConfig[F](config).setPlugins(...), metricsTracker)` |
| `MySQLDataSource.poolingWithBeforeAfter[F](config, ..., before, after)` | `PooledDataSource.fromDataSourceWithBeforeAfter[F](poolConfig, dataSource, before, after)` |
| `config.setMinConnections(n)` / `setMaxConnections(n)` | `ConnectionPoolConfig(minConnections = n, maxConnections = m)`（どちらも必須） |
| `setConnectionTimeout` / `setIdleTimeout` / `setMaxLifetime` / `setValidationTimeout` | `connectionTimeout` / `idleTimeout` / `maxLifetime` / `validationTimeout` |
| `setLeakDetectionThreshold` / `setKeepaliveTime` | `leakDetectionThreshold` / `keepaliveTime`（`Option[FiniteDuration]`） |
| `setMaintenanceInterval` / `setAdaptiveSizing` / `setAdaptiveInterval` / `setAliveBypassWindow` / `setPoolName` | `maintenanceInterval` / `adaptiveSizing` / `adaptiveInterval` / `aliveBypassWindow` / `poolName` |
| `setConnectionTestQuery(query)` | `PooledDataSource.fromDataSource` の引数 `connectionTestQuery = Some(query)` |
| `setLogPoolState(true)` / `setPoolStateLogInterval(d)` | `debug = true`。プールの状態は `maintenanceInterval` ごとに出力されます |

`PooledDataSource.fromDataSource` は `ldbc.effect.Resource` を返します。Cats Effect では、`ldbc.catseffect.toIOResource` で `cats.effect.Resource` に変換します。

```scala
import ldbc.catseffect.{ *, given }
import ldbc.mysql.{ MySQLConfig, MySQLDataSource }
import ldbc.pool.{ ConnectionPoolConfig, PooledDataSource }

val dataSource = MySQLDataSource.fromConfig[IO](config)
val poolConfig = ConnectionPoolConfig(minConnections = 5, maxConnections = 10)

toIOResource(PooledDataSource.fromDataSource[IO](poolConfig, dataSource)).use { pool =>
  val connector = Connector.fromDataSource(pool)
  ...
}
```

各設定の意味は[コネクションプーリング](reference/Pooling.md)を参照してください。

**ネットワークの設定**は fs2 から `ldbc-net` に移ったため、ソースの互換性はありません。

| `ldbc-connector` | `ldbc-mysql` |
|---|---|
| `ldbc.connector.SSL` | `ldbc.net.SSL`（`None` / `Trusted` / `System` と `SSL.Custom(...)`） |
| `SSL.fromKeyStoreFile` / `fromKeyStoreResource` / `fromKeyStore` / `fromSSLContext`（JVM） | `ldbc.net.SSL` に同じ名前のものがあります（JVM のみ） |
| `SSL.fromSecureContext`（Scala.js） | 対応するものはありません。独自の CA は `SSL.Custom(TrustSource.FromPemCerts(...))` で指定します |
| `ssl.withTLSParameters(TLSParameters(...))` | 対応するものはありません。TLS のバージョンは `SSL.Custom(trust, tlsVersions = List("TLSv1.3"))` で選べます（Scala Native を除く）。fs2 の `TLSParameters` のほかの設定はできません |
| `ssl.withFallback(true)` | 対応するものはありません。TLS を求めたのにサーバーが対応していない場合、接続は失敗します |
| `setSocketOptions(List(SocketOption.noDelay(true), ...))`（fs2 の `SocketOption`） | `setSocketOptions(SocketOptions(noDelay = true, keepAlive = ..., sendBufferSize = ..., receiveBufferSize = ...))`（`ldbc.net.SocketOptions`） |
| （TCP 接続のタイムアウトなし） | `setConnectTimeout(d)`（新設） |

使える TLS の設定はプラットフォームによって違います。[プラットフォーム対応](reference/Platforms.md)を参照してください。

**テレメトリとログ**

| `ldbc-connector` | `ldbc-mysql` |
|---|---|
| `pooling` に必要だった `given TracerProvider[F]` / `given MeterProvider[F]`（otel4s） | 不要です。tracer と meter はデータソースやプールに明示的に渡します |
| otel4s の `Tracer` を渡す `setTracer(tracer)` | `ldbc.telemetry.Tracer` を渡す `setTracer(tracer)`。otel4s からは `Otel4sTelemetry.tracerProvider(otel.tracerProvider).tracer(name).get`（`ldbc-otel4s`）で作ります |
| `Connector.fromDataSource(dataSource, Some(logHandler))` | `Connector.fromDataSource(dataSource, logHandler)`（`Option` で包まない） |

詳しくは[テレメトリ](reference/Telemetry.md)を参照してください。

### テレメトリを有効にする

**Cats Effect（otel4s）:**

```scala
libraryDependencies += "io.github.takapi327" %%% "ldbc-otel4s" % "0.9.0"
```

**ZIO（zio-telemetry、JVM のみ）:**

```scala
libraryDependencies += "io.github.takapi327" %% "ldbc-zio-telemetry" % "0.9.0"
```

## まとめ

0.9.x では以下が実現されます。

1. **エフェクト非依存化**: `Async` / `Temporal` / `Concurrent` の型クラス階層により、`IO` / `Task` / `Future` / `Fx` をネイティブに扱える
2. **マルチエフェクト対応**: Cats Effect / ZIO / Future 向けのブリッジを追加。ストリーミングも fs2 / ZStream でネイティブに提供
3. **テレメトリの分離**: DB 非依存の SPI（`ldbc-telemetry`）と、otel4s / zio-telemetry バックエンドの分離
4. **既存ドライバの継続利用**: 既存の `ldbc-connector` は 0.9.x でも利用可能。エフェクト非依存ドライバへ移すかどうかは任意

ただし、エフェクト非依存化にともなって共有モジュール（`ldbc-sql` / `ldbc-core` / `ldbc-dsl`）には破壊的変更があります。`ldbc-connector` を使い続けるプロジェクトでも、`getConnection` の呼び出し・`Query#stream`・`Sync[DBIO]` に該当する箇所は書き換えが必要です。詳しくは「破壊的変更」を参照してください。クエリの組み立て側の API は変わらないため、書き換えは接続の取得とストリーミングの境界に限られます。
