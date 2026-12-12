# Releasing Tide to Maven Central

Tide publishes through the [Central Portal](https://central.sonatype.com/). The published artifacts are the
libraries only — `tide-core`, `tide-micrometer`, and `tide-servlet`. `tide-sim` and `tide-bench` set
`maven.deploy.skip=true` and are never published.

## One-time setup (on the release machine)

1. **Central Portal account + namespace.** Register at [central.sonatype.com](https://central.sonatype.com/)
   and verify the `io.github.dataheadless` namespace (GitHub namespaces verify by creating the prompted repo).
2. **Publishing token.** Generate a user token in the Portal and add it to `~/.m2/settings.xml`:

   ```xml
   <servers>
     <server>
       <id>central</id>
       <username>TOKEN_USERNAME</username>
       <password>TOKEN_PASSWORD</password>
     </server>
   </servers>
   ```

3. **GPG key.** Create a key (`gpg --gen-key`) and publish it to a keyserver
   (`gpg --keyserver keyserver.ubuntu.com --send-keys <KEY_ID>`). The `maven-gpg-plugin` signs every artifact.

## Cutting a release

1. Update [`CHANGELOG.md`](CHANGELOG.md) and set the version (drop `-SNAPSHOT`):

   ```bash
   mvn -q versions:set -DnewVersion=0.1.0 -DgenerateBackupPoms=false
   ```

2. Build, sign, and publish with the `release` profile:

   ```bash
   mvn -Prelease clean deploy
   ```

   This attaches sources + javadoc jars, GPG-signs everything, and uploads a deployment to the Portal.
   `autoPublish` is `false`, so the deployment waits in the Portal for you to **review and release** it
   manually the first few times (flip to `true` once you trust the pipeline).

3. Tag and bump to the next snapshot:

   ```bash
   git commit -am "release: 0.1.0"
   git tag v0.1.0 && git push --tags
   mvn -q versions:set -DnewVersion=0.2.0-SNAPSHOT -DgenerateBackupPoms=false
   git commit -am "chore: back to snapshot (0.2.0-SNAPSHOT)"
   ```

## Versioning

Tide follows [semantic versioning](https://semver.org/). While on `0.x`, the public API (the `Gcra` and
`LimiterRegistry` surface, the servlet filter, and the Micrometer binder) may change between minor versions;
breaking changes are called out in the changelog. The API freezes at `1.0.0`.
