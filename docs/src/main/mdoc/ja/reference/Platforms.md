{%
laika.title = プラットフォーム対応
laika.metadata.language = ja
%}

# プラットフォームごとの対応と制限

ldbc は JVM・Scala.js・Scala Native で動きますが、必要なものや対応している機能はプラットフォームによって違います。このページでは、エフェクト非依存のドライバ `ldbc-mysql` と、その下のネットワーク層 `ldbc-net` について、その違いをまとめます。どのモジュールがどのプラットフォーム向けに公開されているかは、[README](https://github.com/takapi327/ldbc#modules-availability) のモジュールの表を参照してください。

## Scala.js

`ldbc-net` は Node.js の `net` と `tls` モジュールを使うので、Scala.js では **Node.js の上でだけ**動きます。TCP の接続を開けないブラウザでは動きません。

## Scala Native

### 対応している OS

`ldbc-net` は、ネットワークのイベントを Linux では epoll、macOS では kqueue で待ちます。**対応しているのは Linux と macOS だけ**で、ほかの OS ではネットワーク層の起動が `UnsupportedOperationException` で失敗します。

### ネイティブライブラリ

次の 2 つの C ライブラリをインストールし、リンク時と実行時に見つかるようにしておく必要があります。

| ライブラリ | 使うモジュール | 用途 |
|---|---|---|
| [s2n-tls](https://github.com/aws/s2n-tls)（`libs2n`） | `ldbc-net` | TLS |
| OpenSSL の `libcrypto` | `ldbc-authentication-plugin`（`ldbc-mysql` が使う） | パスワード認証のハッシュの計算 |

Homebrew を使う場合（macOS・Linux 共通）:

```shell
brew install s2n openssl
```

Homebrew のように、リンカーが標準で探す場所にライブラリが入らない場合は、ビルドにその場所を教え、実行時にも見えるようにします。

```scala
import scala.scalanative.build.*

nativeConfig ~= { config =>
  config
    .withCompileOptions(config.compileOptions ++ Seq("-I/opt/homebrew/include"))
    .withLinkingOptions(config.linkingOptions ++ Seq("-L/opt/homebrew/lib"))
}
```

```shell
# Linux: 実行時に動的ローダーがライブラリを見つけられるようにする
export LD_LIBRARY_PATH=/home/linuxbrew/.linuxbrew/lib:$LD_LIBRARY_PATH
```

パスはライブラリのインストール先によって変わります（Apple シリコンの macOS は `/opt/homebrew`、Intel の macOS は `/usr/local`、Linux の Homebrew は `/home/linuxbrew/.linuxbrew`）。

## TLS

証明書とホスト名の検証は、どのプラットフォームでも同じように行います。違うのは、TLS をどう設定できるかです。

| 設定 | JVM | Scala.js | Scala Native |
|---|:---:|:---:|:---:|
| `SSL.None` / `SSL.System` / `SSL.Trusted` | ✅ | ✅ | ✅ |
| 信頼の設定を指定した `SSL.Custom`（`TrustSource.System` / `FromPemCerts` / `InsecureTrustAll`） | ✅ | ✅ | ✅ |
| ホスト名の検証を切る（`SSL.Custom(trust, verifyHostname = false)`） | ✅ | ✅ | ✅ |
| TLS のバージョンを選ぶ（`SSL.Custom(trust, tlsVersions = ...)`） | ✅ | ✅ | ❌ |
| クライアント証明書（`SSL.Custom(trust, clientAuth = ...)`、相互 TLS） | ❌ | ❌ | ❌ |
| JVM の `SSLContext` や `KeyStore`（`SSL.fromSSLContext` / `SSL.fromKeyStore*`） | ✅ | ❌ | ❌ |

❌ の設定は、接続を確立するときに `UnsupportedOperationException` で失敗します。

JVM では、MySQL Connector/J と同じく、次の 2 つの方法でクライアント証明書を出せます。

- **接続で指定した KeyStore**: クライアントの鍵を入れた `KeyStore` や `SSLContext` を、`SSL.fromKeyStore*` / `SSL.fromSSLContext` に渡します。`KeyStore` は信頼する CA も兼ねるので、サーバーの CA を信頼する証明書として入れておいてください。
- **JVM のシステムの KeyStore**: `SSL.System`・`SSL.Trusted`・`SSL.Custom` では、`javax.net.ssl.keyStore`（URL かファイルのパス。`javax.net.ssl.keyStorePassword` と `javax.net.ssl.keyStoreType` も使います）のクライアント証明書を出します。Connector/J（`fallbackToSystemKeyStore`）と同じく、設定は接続のたびに読み、鍵のパスワードにはストアのパスワードを使います。

Scala.js と Scala Native では、クライアント証明書にはまだ対応していません。

## どのプラットフォームでも未対応の機能

- **`LOAD DATA LOCAL INFILE`**: クライアントは `CLIENT_LOCAL_FILES` を要求しません。サーバーからローカルのファイルを送るよう求められると、`LOCAL INFILE requests are not supported` で失敗します。代わりに `INSERT` 文やバッチでデータを入れるか、サーバー上のファイルを読む `LOAD DATA INFILE` を使ってください。
