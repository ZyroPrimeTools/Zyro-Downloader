# Platform smoke diagnostics

The four-provider smoke runner supports optional Netscape cookie authentication.

- Trusted CI verification uses the owner-provided cookie secret when configured.
- Pull-request runs do not receive session-cookie secrets; those runs use advisory public-link checks.
- Local runs may be authenticated by supplying the supported cookie environment variable(s), or advisory without them.

On a failed route, the report may include:

- Up to 8 traceback frames (file basename, line, function), plus up to 8 exception-chain type/module entries (no exception messages).
- A strict whitelist of last-frame locals; values are summarized and capped at 200 characters. The `target` local, when present, records only its class/module and impersonation tuple fields.
- Up to 50 sanitized yt-dlp log lines (each capped at 1,000 characters).
- For Twitter/X, the effective extractor-args value, current impersonation target (`null`), and only approved response headers: `content-type`, `x-rate-limit-*`, `x-request-id`, `server`, `cf-ray`, and `date`.

Cookie values, authorization values, arbitrary object representations, exception messages, response bodies, and URL query strings are not included in diagnostic snapshots. Smoke assertions, route fixtures, request headers, extractor arguments, impersonation selection, and the four-platform enforcement gate are unchanged.