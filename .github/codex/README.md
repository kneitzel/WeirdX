# Sol pull request review

The [workflow](../workflows/codex-review.yml) reviews pull requests to the default
branch with GPT-6.2 Sol on GitHub-hosted Linux. GitHub sends the text diff,
previous Sol findings and root AGENTS.md guidance to the OpenAI Responses API. The reviewer has no tools or repository access. Keep
private material and credentials out of commits. Never check out a proposed
revision in this privileged workflow. Authors without write access need a
maintainer to run **Actions → Sol PR review → Run workflow** on the default
branch for the PR number and its exact current head SHA. Use the same procedure
to retry after a failure. Leave both inputs blank to test the connection.

Each new commit needs its own successful **Sol Code Review** status once
enforced. Open a finding on the Files changed tab, push a correction or explain
why you accept it and select **Resolve conversation**. Sol may resolve outdated
threads it created when the new code demonstrates a fix and GitHub grants
permission. Only the isolated resolution job has contents write access in
this workflow. It runs trusted default-branch code with a short-lived GitHub
Actions token and receives no environment secrets. Check the linked threads
after each review. Sol skips threads with replies visible at the last check.
A reply can arrive during resolution. Reopen any discussion that still
needs attention. Builds, human reviews and rights checks remain independent.

Maintainers restrict the **codex-review** environment to the default branch and
set **OPENAI_API_KEY** there. Review changes to protected workflows carefully.
The review covers text, excludes binary contents and stops on incomplete patches,
inputs above 500 KB or invalid results. Split large changes when necessary.
A successful review is neither a release decision nor a rights clearance.
