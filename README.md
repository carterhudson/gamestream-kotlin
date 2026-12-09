# gamestream-kotlin

Talk to a Sunshine or GameStream host from Kotlin, as an already-paired client: read its state, see which app it is
running, and quit that app, the way Moonlight's Quit session does.

Requests go over the host's HTTPS port, presenting the client certificate from pairing and trusting only the host
certificate pinned then. Only that connection reports the running app; the host's plain HTTP port always says none
is running.

Pairing is out of scope: pair with Moonlight (or your own client) first, then reuse its certificates. Streaming is
out of scope too.

This project is not affiliated with Moonlight, Sunshine or NVIDIA. GameStream is NVIDIA's protocol; Sunshine is an
open-source host that implements it.

## Install

On Maven Central:

| Module | Coordinates |
|---|---|
| `gamestream` | `io.github.carterhudson:gamestream:0.1.0` |

```kotlin
dependencies {
    implementation("io.github.carterhudson:gamestream:0.1.0")
}
```

Requires JVM 17. Depends only on kotlinx.coroutines.

## Use

```kotlin
val host = GameStreamHost(
    address = "192.0.2.10",
    httpsPort = 47984, // Sunshine's HTTPS port: five below its HTTP port
    clientCertificatePem = clientCertificate,
    clientKeyPem = clientKey, // unencrypted PKCS#8
    serverCertificatePem = pinnedHostCertificate,
)

val info = host.serverInfo()
if (info.currentGameId != null) {
    val confirmed = host.quit() // waits up to 20 s for the app to close
}
```

Every call throws an `IOException` when the host cannot be reached or presents a different certificate, and a
`GameStreamException` (an `IOException` with the host's `statusCode`) when it answers with an error, such as 401
for an unpaired client.

### Reusing Moonlight-Qt's pairing

Moonlight-Qt keeps its certificates and its first paired host in `Moonlight.conf`. On Linux that is
`~/.config/Moonlight Game Streaming Project/Moonlight.conf`, or under `~/.var/app/com.moonlight_stream.Moonlight/`
for the Flatpak.

```kotlin
val host = MoonlightQtConfig.read(Path("/path/to/Moonlight.conf"))?.host()
```

Moonlight rewrites that file as it exits, so only read it, never write it, while Moonlight may be running.

## Acknowledgements

Built on the protocol work of the [Moonlight](https://moonlight-stream.org) and
[Sunshine](https://github.com/LizardByte/Sunshine) projects. This library shares no code with them.

## AI disclosure

Anthropic's Claude was used for various tasks on this project, including writing and reviewing code, tests and
documentation. All changes were directed and reviewed by the author.

## Releasing

Set `mavenCentralUsername` and `mavenCentralPassword` (a Central Portal token) in `~/.gradle/gradle.properties`, bump
`VERSION_NAME` in `gradle.properties`, then sign with the local gpg agent and release:

```bash
./gradlew publishAndReleaseToMavenCentral -Psigning.gnupg.keyName=<key id> -Psigning.gnupg.executable=gpg
```

## Licence

Apache License 2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE).
