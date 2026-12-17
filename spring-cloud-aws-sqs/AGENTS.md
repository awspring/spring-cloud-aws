# Spring Cloud AWS SQS agent guidelines

Module-specific rules. The repository [AGENTS.md](../AGENTS.md) covers build, code style and commits.

## Architecture

- Read [README.md](README.md) first. It describes the assembly and runtime phases and names the components.

## Code

- The runtime pipeline is asynchronous. Pipeline components return `CompletableFuture`. Blocking calls such as `join()` or `get()` are limited to the blocking API methods (for example `Acknowledgement.acknowledge()` and the synchronous `SqsTemplate` operations) and to lifecycle code.
- Log with SLF4J.
- User-facing changes update [sqs.adoc](../docs/src/main/asciidoc/sqs.adoc).

## Tests

- The test suite requires Docker. Without it the module build fails at test discovery. Unit tests (classes that do not extend `BaseSqsIntegrationTests`) can still be run with `-Dtest=<ClassName>`.
- Test classes end with `Tests`, integration tests with `IntegrationTests`.
- Integration tests live in `src/test/java/io/awspring/cloud/sqs/integration` and extend `BaseSqsIntegrationTests`. The main package of the same name holds the Spring Integration support.
- Test classes and methods run concurrently and share one LocalStack container. Each test uses its own queue names and holds no shared mutable static state.
- Await latches with a timeout and assert the result: `assertThat(latch.await(60, TimeUnit.SECONDS)).isTrue()`.
