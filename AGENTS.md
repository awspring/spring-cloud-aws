# Spring Cloud AWS agent guidelines

Guidelines for coding agents. [CONTRIBUTING.md](CONTRIBUTING.md) remains the reference for humans.

## Build

- Maven build, run from the repository root. Artifacts target Java 17.
- Scope builds to the module you touched: `./mvnw -pl <module> -am verify`. `<module>` is the module's directory path or `:<artifactId>`. `-am` also builds and tests the modules it depends on.
- Single test class: `./mvnw -pl <module> -am test -Dtest=<ClassName> -Dsurefire.failIfNoSpecifiedTests=false`.
- Local Maven builds run Spotless by default (`spotless:apply`), which rewrites Java source files with incorrect formatting. Run the build after your last edit and commit the Spotless changes to files your change touches. Leave formatting changes to unrelated files out; they belong in a separate pull request. To check without modifying files, add `-Dspotless.apply.skip=true`.
- Integration tests start containers through Testcontainers and need Docker. Behavior without Docker varies by module. Report any skipped tests and treat a change with skipped integration tests as unverified.
- After changing docs or configuration properties, run `./mvnw verify -Pdocs-classic -DskipTests`. It regenerates `docs/src/main/asciidoc/_configprops.adoc` from the `@ConfigurationProperties` classes; if the file changed, commit it. Do not edit it by hand. Javadoc errors in its output do not fail the build.

## Code style

- Follow the conventions of the module being changed and match surrounding code. Do not reformat or refactor unrelated code.
- If the module contains an `AGENTS.md` file, read it before making any changes.
- Null-safety with JSpecify: use `org.jspecify.annotations.Nullable`, and give new packages a `package-info.java` with `@NullMarked`.
- New public classes have Javadoc with `@author` and `@since`.
- Check arguments with Spring's `Assert`.
- No `System.out`/`System.err` or `printStackTrace()` in production code.
- Add or update tests for any code change. Use AssertJ for assertions.
- Use static imports for Mockito methods (`mock`, `when`, `given`, `verify`, `any`).
- User-facing changes update the reference docs in `docs/src/main/asciidoc/`.

## What enforces each rule

| Rule | Enforced by |
|---|---|
| Java formatting, import order, license header | Spotless. Local builds apply it; CI fails on unformatted files. |
| Tests pass on JDK 17, 21 and 24 | CI |
| Integration tests run against real containers | CI fails when Docker is unavailable |
| Reference docs build without AsciiDoc warnings | CI, `Validate Docs` job |
| `_configprops.adoc` matches the configuration properties | CI, `Validate Docs` job |
| JSpecify `@Nullable`; new packages have a `package-info.java` with `@NullMarked` | Review |
| New public classes have Javadoc with `@author` and `@since` | Review |
| Arguments checked with Spring's `Assert` | Review |
| No `System.out`/`System.err` or `printStackTrace()` in production code | Review |
| Code changes come with tests; user-facing changes update the reference docs | Review |
| Static imports for Mockito methods | Review |
| Commit subject and PR title format | Review |

Check rules enforced only by review before finishing.

## Commits and pull requests

- Commit subjects and PR titles: imperative, capitalized verb, no trailing period, no `fix:`/`docs:` prefix and no issue number. Pull requests are squash-merged.
- Enclose annotations in backticks in commit messages, titles and descriptions (`@SqsListener`) to avoid mentioning GitHub users.
- Pull requests target `main` and follow `.github/pull_request_template.md`.
- Link the related issue in the PR description (`Fixes #123`).
- Changes must be reviewed by a human who remains accountable for them before being submitted.
