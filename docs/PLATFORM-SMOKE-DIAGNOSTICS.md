# Platform smoke diagnostics

The four-provider smoke runner supports optional Netscape cookie authentication.

- Trusted CI verification uses the owner-provided cookie secret when configured.
- Pull-request runs do not receive session-cookie secrets; those runs use advisory public-link checks.
- Local runs may be authenticated by supplying the supported cookie environment variable(s), or advisory without them.

On a failed route, the report may include:

- Up to 8 traceback frames (file basename, line, function), plus up to 8 exception-chain type/module entries (no exception messages).
- A strict whitelist of last-frame locals; values are summarized and capped at 200 characters. The `target` and request-handler `self` locals, when present, record only class/module, handler name, supported impersonation tuples, and target tuple fields.
- Up to 50 sanitized yt-dlp log lines (each capped at 1,000 characters).
- A UTC ISO-8601 timestamp for each smoke attempt and for report generation; test and resolved URLs are recorded as scheme + host + path only (credentials, query strings, and fragments are stripped).
- For Twitter/X, the effective extractor-args value, current impersonation target (`null`), and only approved response headers: `content-type`, `x-rate-limit-*`, `x-request-id`, `server`, `cf-ray`, and `date`.
- For TikTok, only `x-tt-logid`, `x-tt-trace-id`, `content-type`, `date`, and `server` response headers are recorded. No wildcard header prefixes are allowed for TikTok.

Cookie values, authorization values, arbitrary object representations, exception messages, response bodies, and URL query strings are not included in diagnostic snapshots. Smoke assertions, route fixtures, request headers, extractor arguments, impersonation selection, and the four-platform enforcement gate are unchanged. The workflow now also runs for pull requests targeting the dedicated reliability branch so this stacked diagnostics PR receives CI coverage.

TikTok diagnostic header capture is a strict allowlist. Token/session headers (including `x-ms-*`, `x-token-*`, `authorization`, `cookie`, and `set-cookie`) are excluded. Egress-IP capture is not implemented; it remains out of scope unless a later investigation demonstrates a need.
