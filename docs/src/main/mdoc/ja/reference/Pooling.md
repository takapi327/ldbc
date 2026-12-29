{%
laika.title = コネクションプーリング
laika.metadata.language = ja
%}

# コネクションプーリング

## 概要

`ldbc-pool`は、高性能で安全なデータベースコネクションプーリングを提供する独立モジュールです。エフェクト非依存（`F: Concurrent`）に実装されており、Cats Effect（`IO`）・ZIO（`Task`）・`Fx` のいずれのエフェクトでも利用できます。JVMの伝統的なスレッドベースのプーリング（HikariCPなど）とは異なり、ファイバーベースの並行性モデルを最大限に活用した設計となっています（以下の説明とベンチマークは Cats Effect を例にしています）。

## アーキテクチャ概要

![Connection Pool Architecture](../../img/pooling/ConnectionPoolWithCircuitBreaker.svg)

ldbc-poolのプーリングシステムは、以下の主要コンポーネントで構成されています：

### 1. PooledDataSource

プールの中核となるコンポーネントで、コネクションのライフサイクル全体を管理します。

主な責任：
- コネクションの取得と返却の調整
- プールサイズの管理
- メトリクスの収集
- バックグラウンドタスクの調整

### 2. ConcurrentBag

HikariCPのConcurrentBagからインスピレーションを受けた、高性能な並行データ構造です。ただし、JVMのスレッドではなくCats Effectのファイバー向けに最適化されています。

特徴：
- ロックフリーな操作
- ファイバー間での直接ハンドオフ
- 待機キューの効率的な管理
- `Ref[F]`を使用した原子的な状態管理

### 3. CircuitBreaker

データベースがダウンしている場合の「雷鳴の群れ（Thundering Herd）」問題を防ぐための重要なコンポーネントです。

## CircuitBreakerの詳細

### 状態遷移図

![Circuit Breaker State Transitions](../../img/pooling/CircuitBreakerStateTransition.svg)

### CircuitBreakerの目的

CircuitBreakerパターンは、以下の問題を解決するために実装されています：

1. **雷鳴の群れ（Thundering Herd）問題の防止**
   - データベースが一時的に利用できなくなった後、大量のクライアントが同時に再接続を試みる状況を防ぎます
   - これにより、既に問題を抱えているデータベースへの負荷をさらに増加させることを避けられます

2. **フェイルファスト**
   - データベースが応答しない場合、新しい接続試行を即座に失敗させます
   - これにより、クライアントは長いタイムアウトを待つ必要がなくなります

3. **段階的な回復**
   - Half-Open状態を通じて、サービスが回復したかどうかを慎重にテストします
   - 指数バックオフにより、繰り返し失敗する場合の再試行間隔を徐々に増やします

### 実装の詳細

```scala
trait CircuitBreaker[F[_]]:
  def protect[A](action: F[A]): F[A]
  def state: F[CircuitBreaker.State]
  def reset: F[Unit]
```

設定パラメータ：
- `maxFailures`: Open状態に移行するまでの**連続した**失敗の回数。Closed のあいだに成功すると数え直します（デフォルト: 5）
- `resetTimeout`: Open状態から Half-Open状態への移行までの時間（デフォルト: 60秒）
- `exponentialBackoffFactor`: 失敗時のタイムアウト増加係数（デフォルト: 2.0）
- `maxResetTimeout`: 最大リセットタイムアウト（デフォルト: 5分）

### 動作フロー

1. **Closed（閉）状態**
   - すべてのリクエストが通常通り処理されます
   - 失敗がカウントされ、閾値に達するとOpen状態に移行します

2. **Open（開）状態**
   - すべてのリクエストが即座に失敗します（フェイルファスト）
   - リセットタイムアウト経過後、Half-Open状態への移行を試みます

3. **Half-Open（半開）状態**
   - 単一のテストリクエストを許可します
   - 成功した場合：Closed状態に戻ります
   - 失敗した場合：Open状態に戻り、タイムアウトを指数的に増加させます

## JVMスレッド vs Cats Effectファイバー

### 並行性モデルの違いと特性

![Threads vs Fibers Comparison](../../img/pooling/ThreadsVsFibers.svg)

#### JVMスレッドの特性（HikariCPなど）

**利点:**
- **OSレベルのサポート**: プリエンプティブなスケジューリング
- **既存エコシステム**: 多くのライブラリやツールが対応
- **デバッグツール**: 成熟したプロファイリング・監視ツール
- **シンプルな実行モデル**: 理解しやすい実行フロー

**制約:**
- **メモリ使用量**: スレッドあたり1-2MB
- **コンテキストスイッチ**: カーネルレベルで高コスト
- **スケーラビリティ**: 数千スレッドが実用的な上限
- **ブロッキング**: スレッドが実際にブロックされる

#### Cats Effectファイバーの特性（ldbc-pool）

**利点:**
- **メモリ効率**: ファイバーあたり約150バイト
- **軽量なコンテキストスイッチ**: ユーザー空間での切り替え
- **高スケーラビリティ**: 数百万のファイバーが可能
- **セマンティックブロッキング**: ワーカースレッドは解放される

**制約:**
- **協調的スケジューリング**: 明示的な yield ポイントが必要
- **学習曲線**: 関数型プログラミングの知識が必要
- **エコシステム**: 対応ライブラリが限定的
- **デバッグの複雑さ**: 非同期実行フローの追跡が困難

### プーリング設計への影響

それぞれの並行性モデルの特性により、プーリング実装は異なるアプローチを取ります：

#### スレッドベースプール（HikariCP型）
- **プールサイズ**: OSリソースの制約により慎重な設定が必要
- **待機戦略**: ブロッキング待機、専用スレッドプールの活用
- **適用場面**: CPU集約的なタスク、レガシーシステムとの統合
- **運用**: 既存の監視ツールでの管理が容易

#### ファイバーベースプール（ldbc-pool）
- **プールサイズ**: より大きなプールサイズが可能
- **待機戦略**: 非ブロッキング待機、効率的なリソース共有
- **適用場面**: I/O集約的なタスク、高並行性が必要な環境
- **運用**: Cats Effect対応の監視・管理が必要

## HikariCPとの比較

### 共通点

- 高性能を重視した設計
- ConcurrentBagのようなロックフリーなデータ構造
- プロキシパターンによるコネクション管理
- 自動的なプールサイズ調整

### 相違点

| 特徴             | HikariCP           | ldbc-pool   |
|----------------|--------------------|------------------|
| 並行性モデル         | JVMスレッド            | Cats Effectファイバー |
| ブロッキング処理       | スレッドをブロック          | セマンティックブロッキング    |
| スケーラビリティ       | スレッド数に制限           | ファイバー数はほぼ無制限     |
| CircuitBreaker | 外部ライブラリが必要         | 組み込み             |
| エラー処理          | 例外ベース              | 関数型              |
| リソース管理         | try-with-resources | Resource         |

### 使用シナリオと適用判断

#### ldbc-poolが適している場面：

1. **高並行性環境**
   - 数千の同時接続リクエスト
   - マイクロサービスアーキテクチャ
   - リアクティブアプリケーション

2. **I/Oバウンドなワークロード**
   - 長時間実行されるクエリ
   - 複数のデータベースへの同時アクセス
   - 非同期処理パイプライン

3. **Cats Effectエコシステム**
   - 既にCats Effectを使用している
   - 関数型プログラミングのアプローチを採用
   - 型安全性を重視する環境

#### HikariCPなどスレッドベースプールが適している場面：

1. **既存システムとの統合**
   - レガシーアプリケーション
   - Spring Frameworkなどの従来型フレームワーク
   - JDBC準拠のツールとの互換性

2. **運用面の考慮**
   - 既存の監視・管理ツールの活用
   - 運用チームの既存知識の活用
   - 実績のある安定した実装

3. **シンプルな並行性要件**
   - 中程度の並行接続数
   - 予測可能なワークロード
   - CPU集約的な処理

## プールへの接続の返却

借りた接続が返却されると、プールは次の利用者に渡す前に、借りたときの状態に戻します。

- 利用者が閉じ忘れた文（Statement）を閉じます。
- 自動コミットモードでなければ、開いているトランザクションをロールバックします。
- 利用者が `Connection` の API で変更した自動コミットモード、読み取り専用の設定、トランザクション分離レベル、スキーマ、カタログを元に戻します。自動コミットモードは、元の値と違う場合にだけ設定し直します（HikariCP と同じ）。自動コミットを有効にすると、開いているトランザクションがコミットされるためです。

@:callout(warning)
トランザクションは、`Connection` の API（`setAutoCommit`、`commit`、`rollback`）か、DBIO のコンビネーター（`transaction`、`commit`、`rollback`）で制御してください。`START TRANSACTION`、`BEGIN`、`SET autocommit = 0` などの SQL 文で制御しないでください。プールは、MySQL Connector/J や HikariCP と同じく、API を通じて変更されたトランザクションの状態しか把握できません。SQL 文で始めたトランザクションを終えないまま接続を返却すると、ロールバックされず、次の利用者がそのトランザクションの中で処理を続けることになります。
@:@

ユーザー変数、一時テーブル、`GET_LOCK` で取得した名前付きロックなど、`Connection` の API の外にあるセッションの状態も元に戻しません。

## 接続の確立

`connectionTimeout` は、`getConnection` が接続を待つ最長の時間です。`PooledDataSource.fromDataSource` でプールを作った場合は、物理的な接続を 1 つ確立するのにかけてよい時間の上限にもなります。

- **TCP の接続**: プールは `connectionTimeout` を `DataSource#withConnectTimeout` に渡します。DataSource に設定した `connectTimeout` のほうが短ければ、そちらを使います。そのため、DataSource はプールに渡しても単体で使っても同じように振る舞います。
- **ハンドシェイク**: プールは `connectionTimeout` に 500 ms を足した値を `DataSource#withLoginTimeout` に渡します。HikariCP がドライバにログインタイムアウトを渡すのと同じです。この時点でプールはもう待つのをやめていますが、このタイムアウトがあることで、TCP の接続は受け付けたのに応答しないサーバーへの試行も、続き続けることなく終わり、ソケットを解放します。
- **再試行**: 接続の作成に失敗しても、最初のエラーで取得を失敗にはせず、呼び出し側の `connectionTimeout` の範囲内で作り直します。

`PoolStatus` は、`total`・`active`・`idle`・`waiting` に加えて、確立している途中の接続の数を `creating` で返します。`committed`（`total + creating`）は、プールが持っている接続と、確立すると決めた接続の合計です。

サーキットブレーカーは接続の作成を守ります。`maxFailures` 回**連続して**失敗すると開き、その間に 1 回でも成功すれば数え直します。

## バックグラウンドタスク

ldbc-poolは、プールの健全性を維持するために複数のバックグラウンドタスクを実行します：

### HouseKeeper
- 期限切れコネクションの削除
- アイドルタイムアウトの処理
- 最小コネクション数の維持

### AdaptivePoolSizer
- 使用率メトリクスに基づく動的なプールサイズ調整
- 負荷に応じた拡張と縮小
- クールダウン期間による安定化

### KeepaliveExecutor
- アイドルコネクションの定期的な検証
- 接続の維持とタイムアウトの防止

## 設定例

### 基本的な使用方法

```scala mdoc:silent:nest
import cats.effect.IO
import scala.concurrent.duration.*

import ldbc.dsl.*
import ldbc.mysql.MySQLDataSource
import ldbc.net.SSL
import ldbc.catseffect.{ *, given }
import ldbc.pool.{ ConnectionPoolConfig, PooledDataSource, PoolLogger }

// 接続情報
val datasource = MySQLDataSource
  .build[IO]("localhost", 3306, "myuser")
  .setPassword("mypassword")
  .setDatabase("mydb")
  .setSSL(SSL.Trusted)

// プール設定
val config = ConnectionPoolConfig(
  // プールサイズ設定
  minConnections         = 5,               // 最小接続数
  maxConnections         = 20,              // 最大接続数
  // タイムアウト設定
  connectionTimeout      = 30.seconds,      // 接続取得タイムアウト（デフォルト: 30秒）
  validationTimeout      = 5.seconds,       // 検証タイムアウト（デフォルト: 5秒）
  idleTimeout            = 10.minutes,      // アイドルタイムアウト（デフォルト: 10分）
  maxLifetime            = 30.minutes,      // 最大生存時間（デフォルト: 30分）
  // 検証とヘルスチェック
  aliveBypassWindow      = 500.millis,      // 最近使用時の検証スキップ（デフォルト: 500ms）
  keepaliveTime          = Some(2.minutes), // アイドル検証間隔（デフォルト: なし）
  // リーク検出
  leakDetectionThreshold = Some(2.minutes), // 接続リーク検出（デフォルト: なし）
  // メンテナンス
  maintenanceInterval    = 30.seconds,      // バックグラウンドクリーンアップ間隔（デフォルト: 30秒）
  // アダプティブサイジング
  adaptiveSizing         = true,            // 動的プールサイズ調整（デフォルト: false）
  adaptiveInterval       = 1.minute         // アダプティブサイジング確認間隔（デフォルト: 30秒）
)

// プールデータソースの作成（カスタムテストクエリは fromDataSource の引数で渡す）
val poolResource = PooledDataSource.fromDataSource[IO](
  config,
  datasource,
  connectionTestQuery = Some("SELECT 1")
)

// プールの使用
poolResource.use { pool =>
  sql"SELECT 1".query[Int].to[Option].readOnly(Connector.fromDataSource(pool))
}
```

### メトリクス追跡付きプール

```scala mdoc:silent:nest
import ldbc.effect.Resource
import ldbc.pool.*

val metricsResource = for
  tracker <- Resource.eval(PoolMetricsTracker.inMemory[IO])
  pool    <- PooledDataSource.fromDataSource[IO](
               config,
               datasource,
               metricsTracker = Some(tracker)
             )
yield (pool, tracker)

metricsResource.use { case (pool, tracker) =>
  // プールの使用とメトリクス監視
  for
    _       <- sql"SELECT 1".query[Int].to[Option].readOnly(Connector.fromDataSource(pool))
    metrics <- tracker.getMetrics
    _       <- IO.println(s"総取得数: ${ metrics.totalAcquisitions }")
    _       <- IO.println(s"平均取得時間: ${ metrics.acquisitionTime }")
  yield ()
}
```

### ライフサイクルフック付きプール

```scala mdoc:silent:nest
import ldbc.sql.Connection

case class SessionContext(userId: String, startTime: Long)

val beforeHook: Connection[IO] => IO[SessionContext] = conn =>
  for
    _ <- conn.createStatement().flatMap(_.executeUpdate("SET SESSION sql_mode = 'STRICT_ALL_TABLES'"))
    startTime = System.currentTimeMillis
  yield SessionContext("user123", startTime)

val afterHook: (SessionContext, Connection[IO]) => IO[Unit] = (ctx, conn) =>
  IO.println(s"ユーザー ${ ctx.userId } が接続を ${ System.currentTimeMillis - ctx.startTime }ms 使用")

val poolWithHooks = PooledDataSource.fromDataSourceWithBeforeAfter[IO, SessionContext](
  config,
  datasource,
  before = beforeHook,
  after  = afterHook
)
```

### CircuitBreakerの設定

CircuitBreakerは内部で自動的に設定されますが、現在の実装では以下のデフォルト値が使用されます：

- `maxFailures`: 連続 5 回（Open状態への移行閾値）
- `resetTimeout`: 30秒（Half-Open状態への移行時間）
- `exponentialBackoffFactor`: 2.0（バックオフ係数）
- `maxResetTimeout`: 5分（最大リセットタイムアウト）

## ベンチマーク結果

ldbc-poolとHikariCPのパフォーマンスを、異なるスレッド数で比較したベンチマーク結果を以下に示します。ベンチマークは、SELECT文の実行における並行性能を測定したものです。

### 測定環境
- ベンチマーク内容: SELECT文の並行実行
- 測定対象: ldbc-pool vs HikariCP
- スレッド数: 1, 2, 4, 8, 16

### 結果グラフ

#### スレッド数: 1
![Benchmark Result - Thread 1](../../img/pooling/Select_Thread1.svg)

#### スレッド数: 2
![Benchmark Result - Thread 2](../../img/pooling/Select_Thread2.svg)

#### スレッド数: 4
![Benchmark Result - Thread 4](../../img/pooling/Select_Thread4.svg)

#### スレッド数: 8
![Benchmark Result - Thread 8](../../img/pooling/Select_Thread8.svg)

#### スレッド数: 16
![Benchmark Result - Thread 16](../../img/pooling/Select_Thread16.svg)

### ベンチマーク結果の分析

これらのベンチマーク結果から、以下の傾向が観察されます：

1. **低並行性環境（スレッド数1-2）**
   - 両実装のパフォーマンスは比較的近い値を示します
   - シンプルなワークロードではオーバーヘッドの差が小さいことがわかります

2. **中並行性環境（スレッド数4-8）**
   - 並行性が増すにつれて、それぞれの実装の特性が現れ始めます
   - ファイバーベースの軽量な並行性モデルの影響が観察できます

3. **高並行性環境（スレッド数16）**
   - 高並行性下での両実装の挙動の違いが明確になります
   - リソース効率とスケーラビリティの特性が顕著に現れます

### パフォーマンス特性の考察

ベンチマーク結果は、それぞれのアプローチが持つ固有の特性を反映しています：

**ldbc-pool（ファイバーベース）**
- 軽量な並行性プリミティブによる効率的なリソース利用
- セマンティックブロッキングによるCPU使用率の最適化
- 高並行性下でのスケーラビリティ

**HikariCP（スレッドベース）**
- 成熟した実装による安定したパフォーマンス
- OSレベルのスケジューリングによる公平性
- 既存のJVMツールチェーンとの高い互換性

### 使用シーンごとの推奨

ベンチマーク結果を踏まえた、使用シーンごとの推奨事項：

1. **低〜中程度の並行性が必要な場合**
   - 両実装とも十分なパフォーマンスを提供
   - 既存のインフラやチームの経験に基づいて選択

2. **高並行性が要求される場合**
   - アプリケーションの特性（I/O中心 vs CPU中心）を考慮
   - 運用面での要件（監視、デバッグ、トラブルシューティング）も検討

3. **動的なワークロードの場合**
   - アダプティブプールサイジングの活用を検討
   - CircuitBreakerによる障害時の挙動も重要な選択基準

重要な点は、ベンチマーク結果は特定の条件下での測定値であり、実際のアプリケーションでのパフォーマンスは、ワークロードの特性、データベースの設定、ネットワーク環境など、多くの要因に影響されることです。本番環境への適用前には、実際のワークロードでのテストを推奨します。

## まとめ

ldbc-poolのプーリングシステムは、Cats Effectの並行性モデルを活用した実装です。CircuitBreakerパターンを組み込むことで、データベース障害時の回復力を高めています。

ファイバーベースとスレッドベースのアプローチには、それぞれ長所と短所があります。アプリケーションの要件、既存のインフラストラクチャ、チームのスキルセット、運用面の考慮事項などを総合的に評価して、適切な選択をすることが重要です。

ldbc-poolは、特に高並行性が求められる環境や、Cats Effectエコシステムを採用している場合に、その特性を最大限に活用できる選択肢となります。
