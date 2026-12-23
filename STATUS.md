# Status

Last updated: 2026-12-23

**Goal:** Kotlin as a first-class language on Cloudflare Workers, at feature parity with [workers-rs](https://github.com/cloudflare/workers-rs). The features are in place; the [README](README.md) has the comparison. Those marked 💰 are left for later on purpose.

## Open: release `0.1.0-alpha`

The packages are built from commit `0375056` and uploaded to Maven Central, but not public yet. The maintainer has to click **Publish** on both deployments (the libraries and the Gradle plugin) at <https://central.sonatype.com/publishing/deployments>.

They are public once [this file](https://repo1.maven.org/maven2/dev/gwunderlabs/workerkt/worker-kt/0.1.0-alpha/worker-kt-0.1.0-alpha.pom) no longer answers 404. A published version cannot be changed.

## Next, once it is public

1. Test the real download in a fresh project, without the local Maven repository.
2. Update the README, examples and template to `0.1.0-alpha`. The README still says to publish to the local Maven repository first.

## Recently done

- `examples/petclinic`: Spring PetClinic with Ktor and Koin, running as a Worker and on the JVM from the same code. It is deployed as a public demo.
