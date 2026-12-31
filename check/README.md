Daily check of the app. Everything runs on this machine against an invented provider and invented services; `live.js` alone reads what is really published.

    node check/live.js                                  # the published files are whole
    node check/audit.js ui/index.html                   # every screen on TV, phone and PC
    node check/chaos.js ui/index.html tv hang           # services that fail: down | hang | junk | cut

Each ends with `BAD <number>`; 0 is good. Needs Node, Playwright with Chromium, and openssl.
