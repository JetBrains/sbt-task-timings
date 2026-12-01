# Pull request review policy

- Collaborators with Write, Maintain, or Admin access may merge pull requests
  without another person's approval. This includes human and automation
  accounts and applies automatically when repository access changes.
- [CODEOWNERS](CODEOWNERS) identifies reviewers; it does not grant the bypass.
  GitHub does not count an author's own review as an approval, so this policy
  uses a bypass of the approval requirement instead.
- Without the bypass, pull requests require one code-owner approval. New
  changes dismiss stale approvals, and the last push requires approval from
  someone other than the person who pushed it.
- GitHub's [pull-request-only bypass](https://docs.github.com/en/rest/repos/rules#create-a-repository-ruleset)
  is granted to the person merging, not conditional on the PR author. It also
  permits a writer to waive approval on an externally authored PR. Independent
  review of external contributions is therefore not guaranteed by this policy.
- Pull requests remain mandatory for `master` and `main`. Conversation resolution
  and protection against force pushes and deletion apply to everyone.
- `master` also requires the up-to-date `sbt-task-timings Build & Test` check.
  The review bypass does not bypass this check or the other branch protections.

## Repository settings

The [review ruleset](rulesets/maintainer-reviews.json) grants a pull-request-only
bypass to these built-in repository roles:

| Role | GitHub role ID |
| --- | --- |
| Write | 4 |
| Maintain | 2 |
| Admin | 5 |

No individual users or teams are listed in the bypass. Read and Triage access
do not grant it. Managing repository access also manages eligibility for this
bypass.

GitHub does not apply settings files automatically when a PR is merged. A
repository administrator must apply the configuration separately:

1. Create the review ruleset from the reviewed checkout:

   ```sh
   gh api --method POST repos/JetBrains/sbt-task-timings/rulesets \
     -H 'X-GitHub-Api-Version: 2026-03-10' \
     --input .github/rulesets/maintainer-reviews.json
   ```

2. Verify that the ruleset is active for `master` and `main`, requires one
   code-owner approval, and lists only Write, Maintain, and Admin for
   pull-request-only bypass. Then move approval enforcement out of classic
   branch protection:

   ```sh
   for branch in master main; do
     gh api --method PATCH \
       "repos/JetBrains/sbt-task-timings/branches/$branch/protection/required_pull_request_reviews" \
       -F required_approving_review_count=0 \
       -F require_code_owner_reviews=false \
       -F require_last_push_approval=false
   done
   ```

3. Keep the classic **Require a pull request before merging** rule enabled.
   Verify that required checks, administrator enforcement, conversation
   resolution, and force-push/deletion protections are unchanged. Confirm that
   writers can bypass only the review ruleset while merging a PR.

The review ruleset and classic branch protection both apply. Keeping the
non-bypassable protections in classic branch protection prevents the review
bypass from allowing direct pushes or skipping CI.
