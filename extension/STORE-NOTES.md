# Chrome Web Store listing notes

Upload `fixed/focus-filter-suite-chrome-<version>.zip` (made by `scripts/build-extensions.sh`). It holds the same
files as the Edge zip: `browser.js` tells Chrome and Edge apart at run time and the manifest has nothing Edge-only.
The build script stops if the description is over 132 characters, the manifest has `update_url` or `key`, or a
page or the background loads a script from the web.

## Single purpose

Focus Filter Suite blocks or limits distracting websites according to rules the user writes, and makes any
loosening of those rules wait out a delay the user chose.

## Permission justifications

| Permission | Why |
|---|---|
| `storage` | Keeps the user's rules, settings, time used today and waiting changes. `storage.sync` carries rules between the user's own browsers. |
| `alarms` | Applies waiting changes when their delay ends, ends trials and sessions on time, and runs the optional sync. |
| Host access `<all_urls>` | The rules can name any website, so the content scripts must run on every page to block it, hide parts of it, count time on it or show the block screen. The background also reaches, only when the user sets them up: `api.anthropic.com` (AI page checks with the user's own key), `api.github.com` / `gist.githubusercontent.com` (the user's own private gist for sync), and `127.0.0.1` / `localhost` (a local AI model the user runs). |
| `http://127.0.0.1/*`, `http://localhost/*` | The local AI model and the Focus Filter Suite Mac app's local helper, both on the user's own computer. |
| `storage.managed_schema` | Lets an administrator or a parent set rules through policy. |
| `commands` (keyboard shortcuts, no permission prompt) | Start the last session, open Today. |

## Data use (Privacy practices tab)

- Website content: only when the user writes a `check` rule and sets up an AI. The page's address, title and a
  short excerpt (no excerpt on pages with a password field) go to the AI the user chose: Anthropic with the user's
  own key, or a model on the user's own computer. Nothing goes to the developer.
- Sync: the user's rules and settings go to the user's own private GitHub gist with the user's own token.
- No analytics, no advertising, no sale or transfer of data. Nothing is collected by the developer.

## Remote code

None. Every script is in the package. Rules downloaded from the user's gist are text that the extension's own code
reads; they are never run as code. No `eval`, no `new Function`, no scripts from the web.

## Notes for review

- To test: open the options page, Rules tab, type `block example.com`, then visit example.com.
- The AI check needs an Anthropic API key or a local model; without one, `check` rules are shown as needing an AI
  and every other rule still works.
