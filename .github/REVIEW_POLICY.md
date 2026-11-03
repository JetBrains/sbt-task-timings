# Pull request review policy

- Code owners are `@unkarjedy` (Dmitrii), `@vasilmkd` (Vasil), and
  `@azdrojowa123` (Alexandra), as listed in [CODEOWNERS](CODEOWNERS).
- A code owner may review and merge their own pull request without a second
  person's approval. GitHub does not count an author's review as an approval;
  this policy uses a bypass of the approval requirement instead.
- Other pull requests normally require one code-owner approval, not approval
  from every owner. New changes dismiss stale approvals, and the last push
  requires approval from someone other than the person who pushed it.
- GitHub's [pull-request-only bypass](https://docs.github.com/en/rest/repos/rules#create-a-repository-ruleset)
  is granted to the person merging, not conditional on the PR author. It also
  permits a code owner to waive approval on another person's PR.
- Pull requests remain mandatory for `master` and `main`. Conversation resolution
  and protection against force pushes and deletion apply to everyone.
- `master` also requires the up-to-date `sbt-task-timings Build & Test` check.
  The code-owner bypass does not bypass this check or the other branch protections.

## Repository settings

The [review ruleset](rulesets/maintainer-reviews.json) grants a pull-request-only
bypass to the three code owners above. Update the ruleset's user IDs together
with `CODEOWNERS` when ownership changes.

GitHub does not apply settings files automatically when a PR is merged. After
this policy is reviewed and merged, a repository administrator must apply it:

1. Create the review ruleset from the merged `master` checkout:

   ```sh
   gh api --method POST repos/JetBrains/sbt-task-timings/rulesets \
     -H 'X-GitHub-Api-Version: 2026-03-10' \
     --input .github/rulesets/maintainer-reviews.json
   ```

2. Verify that the ruleset is active for `master` and `main`, requires one
   code-owner approval, and lists only these three users for pull-request-only
   bypass. Then move approval enforcement out of classic branch protection:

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
   code owners can bypass only the review ruleset while merging a PR.

The review ruleset and classic branch protection both apply. Keeping the
non-bypassable protections in classic branch protection prevents the review
bypass from allowing direct pushes or skipping CI.
