# x-swipe-patch

Morphe patch bundle with patches for two apps: X (`com.twitter.android`) and
Google Maps (`com.google.android.apps.maps`).

## Commit scopes are load-bearing

Every release commit (`fix:`, `feat:`, `bump:`, `perf:`) MUST carry the app it
changes as its conventional-commit scope, exactly as Morphe Manager knows the
app:

- `fix(X): ...` for X changes
- `fix(Google Maps): ...` for Google Maps changes

Why: Morphe Manager decides whether a patched app has a patch update waiting
by reading this repo's changelog. Because the bundle lists two apps, it
narrows each release to the apps its changelog bullets name, matching the
bold scope (`**X:**`). An unscoped bullet only counts if its text mentions
the app name (3+ characters, so a bare "X" never counts) or quotes a patch
name in backticks. Unscoped X releases therefore never flag X for re-patch
in Morphe Manager and look like silent updates. This already happened with
v1.6.0 and v1.6.1.

If a change touches both apps, make one commit per app, each with its scope.
