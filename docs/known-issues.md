# Known issues and limitations

[Heddle](../README.md) is a language server that runs a repo's real language
servers behind it, wherever each one needs to run. It's an early prototype.

These are the gaps we know about, grouped by where
you'd notice them. [DESIGN.md](../DESIGN.md) has the reasoning behind several of
them, under "Pinned for later".

## Language features

- **Some requests are answered by only one server.** When several servers
  handle a file, hover, definition, rename, formatting and the like go to the
  server type with the highest `priority`. Completion, code actions, references
  and a few others are combined from all of them. Beyond dropping duplicate
  references and workspace symbols, and labelling code actions with their
  server type, Heddle only concatenates them.
- **Semantic tokens from several servers can be miscoloured.** Semantic tokens
  are highlighting that a backend works out from what it knows about the code,
  such as telling a parameter from a method call. That goes beyond what the
  editor's own syntax highlighting can tell. Each backend announces a legend, a
  numbered list of the token types it uses. It then sends each token's type as
  a number from that list. Since the client sees Heddle as one server, it
  decodes every token with the one legend it was given. When backends number
  their token types differently, only one backend's legend is used. Another
  backend's numbers then point at the wrong types in that legend. The editor
  colours those tokens as the types they point at.
- **Semantic tokens and on-type formatting need `--eager` in some clients.**
  Without it, Heddle can only offer them to clients that accept
  registrations after startup.
- **A feature that a server registers itself is registered once for each
  scope it runs in.** Clients such as VS Code may then ask Heddle, and show
  the answer, once per registration. Commands are the exception. Heddle
  merges those into a registration of its own, which lists each command once.
- **Pulled diagnostics are always reported in full.** With pulled
  diagnostics, a client asks the server for a file's diagnostics. It normally
  sends back the result ID from the last answer, which lets the server answer
  "unchanged" if nothing has changed. Heddle answers with one report, merged
  from every backend for the file. That report can't carry an ID that means
  anything to all of them. Heddle therefore drops the IDs. Each backend then
  works out and sends every diagnostic again on each pull.
- **The client sends the whole file on every change.** Heddle asks for it
  that way, to keep each open file's text for backends that start later. With
  incremental sync, the client would send only the range that changed.
  Instead, a backend that syncs incrementally gets each change as one edit
  replacing the whole text. Messages are larger as a result. Heddle could fix
  this by asking the client for incremental changes, applying each edit to its
  own copy of the text, and passing the edits on to the backends that sync
  incrementally. It can already apply ranged edits to the text it keeps.
  DESIGN.md pins this for later, under "Incremental sync from the client", in
  case sending the whole text proves too slow.
  [ADR 0017](adr/0017-send-changes-in-each-backends-sync-kind.md) covers
  how Heddle converts changes for each backend today.
- **File operations and workspace folder changes aren't passed on.** Servers
  aren't told about files you rename, create or delete through the editor, or
  about folders added to the workspace.
- **No formatters.** Formatters that aren't language servers, such as
  Prettier, can't be run through Heddle yet.
- **A server may answer with nothing until it has indexed.** Some servers,
  such as ruby-lsp, answer hover and definition with an empty result while
  they index after starting. Heddle passes that answer on, since it can't
  tell "not ready yet" from "nothing to say". Your editor shows the server's
  indexing progress. Once that finishes, try again.
- **Paths in some unusual forms aren't translated.** A `file://` URI whose path
  contains an unencoded `(` or `'` is cut short there. A bare path containing a
  space isn't translated at all.

## Starting, stopping and failures

- **Without `--eager`, a server starts when you first open one of its files.**
  Until then, workspace symbol search and references don't cover it, and
  clients that only use what a server announces at startup won't use its
  features. `--eager` starts every server; there's no way to choose some.
- **While a server starts, combined answers leave it out.** Completion, code
  actions, references and the like come only from the servers that have
  started, unless none has. A server whose `prepare` pulls an image can take a
  couple of minutes. Ask again once it has started to include its results.
- **A server that failed starts again only when you open one of its files**,
  and no sooner than 30 s after it failed.
- **With `--eager`, a server that takes longer than 30 s can't add to what was
  announced.** The client won't run its extra commands (except through the
  Neovim module), use its extra trigger characters, or use its semantic token
  legend.
- **Containers started by a runner's `prepare` keep running.** There's no
  teardown step yet, so you'll need to stop them yourself.
- **If Heddle exits while a backend's `prepare` command is still running,
  Heddle doesn't stop that process.** Heddle tells backends to exit over their
  LSP connection. A backend doesn't have one until `prepare` has finished and
  its server has started. Whatever `prepare` was starting keeps going. A `stop`
  template, pinned in [DESIGN.md](../DESIGN.md), would cover this too.
- **The config is read once.** After editing it, restart Heddle (or your
  editor's client).

## Paths and fetched files

- **Fetched copies are read-only.** Edits need the real file, under an entry in
  `paths`.
- **Nothing cleans up fetched copies.** By default they live under the
  system's temp directory. Tools such as `nix develop` give each shell a new
  one, which leaves an old cache behind each time. The `cache` table can keep
  them somewhere stable, such as `xdg = true`, but nothing sweeps that either.
  See [Paths and fetched files](configuring.md#paths-and-fetched-files).
- **A runner that uses `docker run` needs its mounts listed twice**, once in
  its arguments and again in `paths`.

## Editors and agents

- **There's no VS Code extension of Heddle's own.** The third-party Simple LSP
  Client extension can start it, but doesn't turn off your usual servers. See
  [VS Code](editors.md#vs-code).
- **Neovim needs the module to run servers' commands**, unless you use
  `--eager`. Neovim only runs commands announced at startup.
- **It hasn't been tried through an MCP bridge yet.**
- **It has only been tried with ruby-lsp and RuboCop**, in Docker Compose on
  macOS, from Neovim 0.12, from VS Code 1.143 through Simple LSP Client, and
  from Claude Code's `LSP` tool through the plugin.

## Building and platforms

- **There's no tagged release yet**, only the `edge` prerelease, built from
  every push to `main`.
- **The macOS binary isn't signed or notarised.** macOS refuses to run it if a
  browser downloaded it. See [Installing it](../README.md#installing-it).
- **Building it yourself needs the Nix dev shell**, which provides Jolt for
  aarch64 macOS and for aarch64 and x86_64 Linux only.
- **Linux binaries need glibc 2.28 or newer**, which rules out musl-based
  systems such as Alpine.
- **Windows hosts and remote Docker contexts aren't supported.**
- **Some TOML mistakes are reported poorly.** Invalid TOML is reported only by
  line and column. A table declared twice replaces the first without an error.
- **Jolt can't fetch Maven dependencies behind an HTTP proxy**, since its
  resolver ignores `HTTPS_PROXY`.
