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
- For TikTok, only `x-tt-logid`, `x-tt-trace-id`, `content-type`, `date`, and `server` response headers are recorded. No wildcard header prefixes are allowed for TikTok. Each selected header value is capped at 200 characters.

Cookie values, authorization values, arbitrary object representations, exception messages, full/raw response bodies, response streams, and URL query strings are not included in diagnostic snapshots. For TikTok only, a preview of an already-materialized extractor-local payload may be recorded, capped at 500 characters after redaction. The runner does not issue an additional `response.read()` or consume a response stream independently. For TikTok JSON and HTML error responses, it wraps the normal read call, records at most 10,000 bytes that yt-dlp itself consumes, and returns the exact original bytes unchanged. HTML previews retain only recognized generic error phrases; arbitrary page text is omitted. Smoke assertions, route fixtures, request headers, extractor arguments, impersonation selection, and the four-platform enforcement gate are unchanged. The workflow already runs for pull requests targeting the dedicated reliability branch.

TikTok diagnostic header capture is a strict allowlist. Token/session headers (including `x-ms-*`, `x-token-*`, `authorization`, `cookie`, and `set-cookie`) are excluded. Egress-IP capture is not implemented; it remains out of scope unless a later investigation demonstrates a need.


## TikTok extractor-error response context (PR #11)

The exception snapshot now searches up to 64 traceback frames (rather than only
the final frame) for already-materialized response/status/payload locals. This
covers the case where an extractor receives or parses a response in an earlier
frame and raises an `ExtractorError` later.

The TikTok `request_diagnostics` object may contain:

- `exception_path`: `network_level`, `extractor_level`,
  `ytdlp_download_level`, or `other`.
- `response_status`: status only when an exposed response/status local exists.
- `response_headers`: strict five-header allowlist; each value is capped at
  200 characters.
- `response_body_preview`: at most 500 characters from an already-materialized
  local named `body`, `data`, `response_body`, `response_data`, `content`,
  or `text`, or from the bounded observer on JSON/HTML bytes yt-dlp itself reads.
- `body_preview_source`: `response_read_observer` when bytes were observed as
  yt-dlp consumed a JSON or HTML response, or `extractor_local_payload` for an exposed
  extractor-local payload. Neither source causes an additional network read. For HTML, only generic error phrases (such as an IP-block message) survive; arbitrary page text and identifying content are omitted.

Before truncation, the preview redacts token/access-token/refresh-token, cookie,
set-cookie, authorization, session ID, CSRF token, password and secret fields;
Bearer and JWT-like values; long opaque strings; email and phone-like values;
and complete URLs. A source larger than 10,000 bytes/characters is omitted.
Ordinary platform error text (for example, an IP-block message) is preserved.

If yt-dlp does not expose a response, status, or payload in the bounded
traceback/exception context, the report leaves the corresponding field null or
empty. Missing fields are not evidence of HTTP 200, nor proof that no response
occurred. The diagnostic capture does not change provider behavior,
authentication, retry behavior, or the smoke gate.
