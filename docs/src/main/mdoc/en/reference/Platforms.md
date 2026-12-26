{%
laika.title = Platform Support
laika.metadata.language = en
%}

# Platform Support and Limitations

ldbc runs on the JVM, Scala.js and Scala Native, but the platforms differ in what they need and in what they support. This page lists those differences for the effect-agnostic driver `ldbc-mysql` and the network layer under it, `ldbc-net`. Which modules are published for which platform is shown in the module table of the [README](https://github.com/takapi327/ldbc#modules-availability).

## Scala.js

`ldbc-net` uses the Node.js `net` and `tls` modules, so on Scala.js ldbc runs **on Node.js only**. It does not run in a browser, which cannot open TCP connections.

## Scala Native

### Supported operating systems

`ldbc-net` waits for network events with epoll on Linux and with kqueue on macOS. **Only Linux and macOS are supported**; on any other operating system the network layer fails to start with `UnsupportedOperationException`.

### Native libraries

Two C libraries must be installed, and found by the linker and at run time:

| Library | Used by | For |
|---|---|---|
| [s2n-tls](https://github.com/aws/s2n-tls) (`libs2n`) | `ldbc-net` | TLS |
| OpenSSL `libcrypto` | `ldbc-authentication-plugin` (used by `ldbc-mysql`) | The hashes of password authentication |

With Homebrew, on macOS or on Linux:

```shell
brew install s2n openssl
```

When the libraries are not in a directory the linker searches by default, as with Homebrew, point the build at them and make them visible at run time:

```scala
import scala.scalanative.build.*

nativeConfig ~= { config =>
  config
    .withCompileOptions(config.compileOptions ++ Seq("-I/opt/homebrew/include"))
    .withLinkingOptions(config.linkingOptions ++ Seq("-L/opt/homebrew/lib"))
}
```

```shell
# Linux: let the dynamic loader find the libraries at run time
export LD_LIBRARY_PATH=/home/linuxbrew/.linuxbrew/lib:$LD_LIBRARY_PATH
```

The paths depend on where the libraries are installed (`/opt/homebrew` on Apple silicon macOS, `/usr/local` on Intel macOS, `/home/linuxbrew/.linuxbrew` for Homebrew on Linux).

## TLS

Certificate and hostname verification work the same way on every platform. The platforms differ in how TLS can be configured:

| Configuration | JVM | Scala.js | Scala Native |
|---|:---:|:---:|:---:|
| `SSL.None` / `SSL.System` / `SSL.Trusted` | ✅ | ✅ | ✅ |
| `SSL.Custom` with a trust source (`TrustSource.System` / `FromPemCerts` / `InsecureTrustAll`) | ✅ | ✅ | ✅ |
| Turning hostname verification off (`SSL.Custom(trust, verifyHostname = false)`) | ✅ | ✅ | ✅ |
| Choosing the TLS versions (`SSL.Custom(trust, tlsVersions = ...)`) | ✅ | ✅ | ❌ |
| Client certificates (`SSL.Custom(trust, clientAuth = ...)`, mutual TLS) | ❌ | ❌ | ❌ |
| A JVM `SSLContext` or `KeyStore` (`SSL.fromSSLContext` / `SSL.fromKeyStore*`) | ✅ | ❌ | ❌ |

A configuration marked ❌ fails when the connection is established, with `UnsupportedOperationException`.

On the JVM, a client certificate can still be presented in two ways, as with MySQL Connector/J:

- **A key store the connection names**: `SSL.fromKeyStore*` / `SSL.fromSSLContext`, with the client's key in the `KeyStore` or `SSLContext`. The `KeyStore` also supplies the trusted CAs, so add the server's CA to it as a trusted certificate.
- **The JVM's system key store**: with `SSL.System`, `SSL.Trusted` or `SSL.Custom`, the client certificate in `javax.net.ssl.keyStore` (a URL or a file path, with `javax.net.ssl.keyStorePassword` and `javax.net.ssl.keyStoreType`) is presented. As in Connector/J (`fallbackToSystemKeyStore`), the properties are read for every connection, and the store password also protects the key.

On Scala.js and Scala Native, client certificates are not supported yet.

## Features not supported on any platform

- **`LOAD DATA LOCAL INFILE`**: the client does not request `CLIENT_LOCAL_FILES`, and a request from the server to send a local file fails with `LOCAL INFILE requests are not supported`. Load the data with `INSERT` statements or batches instead, or with `LOAD DATA INFILE` reading a file on the server.
