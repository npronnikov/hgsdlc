# Source Control SCM Contract

## Scope

Align the Source Control SCM client with the supplied Swagger contract without adding dedicated DTOs or refactoring existing string literals into constants.

## HTTP contract

- Create a pull request with `POST /sc/api/v3/repos/{tenant}/{project}/{repository}/pulls`.
- Send only `title`, `head`, `base`, and optional `body`.
- Enforce the documented limits: 100 characters for `title`, `head`, and `base`; 512 characters for `body`.
- Read the pull request index from `PRInfo.index`, falling back to the final numeric path segment of the `Location` response header.
- Read the user-facing URL from `PRInfo.html_url`, falling back to `PRInfo.url` and then the resolved `Location` URL.
- Poll with `GET /sc/api/v3/repos/{tenant}/{project}/{repository}/pulls/{index}`.
- Derive merge state only from `PRInfo.state`; read the merge SHA from `PRInfo.merge_commit_sha`.

## Provider routing and tenant resolution

- Canonicalize `source control`, `source_control`, and `source-control` to `source-control` at the router boundary.
- Keep the existing tenant map and fallback behavior.
- Cover all five documented tenant hosts, the optional `api.` host prefix, unknown-host fallback, and configured API URL overrides.
- Do not send `X-SC-Url` to Source Control. In hgsdlc, the provider's configurable `api_base_url` is the equivalent input used to select the instance and tenant.

## Verification

- Add focused request/response tests before implementation and confirm they fail for the expected missing behavior.
- Run the SCM client and routing tests after each minimal change.
- Run the complete backend test suite before completion.
