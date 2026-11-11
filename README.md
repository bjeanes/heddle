# Heddle

> A heddle is the part of a loom that lifts _selected_ warp threads for the
> weft to pass between. Heddle does much the same for language servers, picking
> out the ones that match each file in a repo.

Editors and agents expect to start a project's language servers themselves,
on the host, one per language. Plenty of projects don't fit that. Their
dependencies might only be installed in a container, or two parts of the repo
might need different versions of the same server.

Heddle is a central place to define a project's language servers, in a
config checked into the repo, for any editor or agent to use. To your editor,
to Claude Code through its plugin, or to another agent's MCP bridge, Heddle is
one ordinary language server. Behind that, it starts the right servers for each
part of the repo, wherever they need to run, such as on the host or inside each
service's Compose container.
It translates paths in both directions. When a server points at a file that
only exists where it runs, such as an installed gem, Heddle copies the file
out so you can open it.

## How it fits together

Normally, an editor runs each language server itself. It starts the server as
a subprocess and talks LSP to it over the server's stdin and stdout. The first
message is `initialize`, in which the editor names the workspace it opened. The
server answers with the features it offers, such as hover, completion and
code actions. The editor then tells it about each file you open and change,
and asks it about them.

Heddle takes that server's place. Your editor or agent, which I'll call the
client, starts `heddle` as though it were one ordinary language server. Heddle
reads the repo's config, then starts the real servers behind it:

```mermaid
flowchart LR
  client["editor or agent"] --> heddle
  heddle -- "compose runner" --> api["backend: ruby-lsp for services/api, in the api container"]
  heddle -- "compose runner" --> billing["backend: ruby-lsp for services/billing, in the billing container"]
  heddle -- "no runner" --> root["backend: rubocop for ., on your machine"]
```

The config names a few kinds of thing, which the rest of this README uses:

- A **server type** is a kind of language server, such as ruby-lsp, and which
  files it handles. You name each one in the config.
- A **scope** is a directory in the repo, such as a service's, and how each
  server type should be started for the files under it.
- A **backend** is one running server that Heddle started, through a runner or
  directly, for one server type in one scope. Two Ruby services with a scope
  each get two ruby-lsp backends, each a process of its own.
- A **runner** is a set of command templates that start a server somewhere,
  such as with `docker compose exec`. Without a runner, Heddle runs the
  server's command directly on your machine.

By default, Heddle answers `initialize` itself, before it starts any backends.
When you open a file, it starts the backends for that file, if they aren't
running yet. LSP lets a server register more features with the client after
`initialize`. As each backend starts, Heddle registers that backend's features
for its files. From then on, Heddle sends a request that wants one answer,
such as hover, to one of the file's backends. It sends the rest to all of them
and combines their answers.

Some clients only use the features a server announced in reply to
`initialize`. Since Heddle answers before any backend has started, those
clients miss the backends' features unless you use `--eager`, which
[Starting servers eagerly](docs/cli.md#starting-servers-eagerly) covers.

Each client starts a Heddle process of its own. Each process starts its own
backends, which it doesn't share with any other Heddle process. Say your editor
and Claude Code both have the same repo open, and both have used ruby-lsp in
`services/api`. Two ruby-lsps then run for that scope, one for each client.
With the [`docker-run` runner](docs/runners.md#example-runners), that also
means two containers.

## Why you might use it

- **A multi-service monorepo.** Each service's servers run in that service's
  own container, with the language and gem versions it actually uses. Two Ruby
  services on different Ruby versions each get a ruby-lsp of their own.
- **A single polyglot app**, such as Rails with TypeScript, Tailwind and
  ESLint. Your editor configures one server, Heddle, instead of four. It sends
  each file to every server that handles it, and merges their diagnostics and
  code actions into one answer.
- **One config for the whole team.** Without Heddle, each teammate configures
  the same several language servers in their own editor, with nothing to stop
  two of them answering the same request or reporting the same problem twice.
  Instead, the servers are defined once, in the repo. Whoever opens it gets the
  same servers, whichever editor they use.
- **Agents.** Claude Code uses Heddle directly, through
  [its plugin](docs/claude-code.md), as the language server behind Claude's
  `LSP` tool.
  Other agents can reach it through an MCP bridge such as mcp-language-server,
  which starts one server for one workspace. Either way, Heddle is how an agent
  gets every language in the repo through that one server. With
  [`--eager`](docs/cli.md#starting-servers-eagerly), workspace symbol search
  works from the agent's first request.
- **A containerised or remote toolchain, even for one service.** The app runs
  in Docker, in a Nix shell or over SSH, while your editor stays on the host.
  You write a [runner](docs/runners.md) that wraps the server's command, such
  as `docker compose exec`, `nix develop --command` or `ssh`.
  Since Heddle maps paths between the two sides and fetches files that only
  exist on the server's side, go-to-definition keeps working inside your
  installed packages.
- **Pinned versions.** Each server runs from the project's own bundle or
  environment. You get the versions the project pins, instead of whatever
  happens to be installed globally.

Heddle also searches workspace symbols across every server that's running. It
runs each LSP command, such as the fix behind a code action, on a backend that
offers it. If a backend fails or stops, Heddle shows you a message saying why.
It starts the backend again the next time you open one of its files, and no
sooner than 30 s after. `heddle init` writes a starter config, `heddle check`
checks one, and you can [trace every message](docs/cli.md#tracing-messages) to
a file.

## Why you might not

- **It's brand new.** Heddle is an early prototype, and has only been tried
  with a few servers and editors. Expect rough edges.
  [docs/known-issues.md](docs/known-issues.md) lists the ones we know about.
- **It was built with AI.** Most of the code was written by Claude Code, an
  AI coding agent, with me directing the design. It has tests, but it hasn't
  had the scrutiny of a project that people have relied on for years.
- **Your current setup may be fine.** If your editor already starts the
  servers you need on the host, and they work, Heddle adds a process between
  your editor and those servers for little in return. It's for the
  scenarios above.
- **It's one more layer to debug.** When something goes wrong, the cause
  could be the server, the runner that starts it, or Heddle itself.

## Installing it

Each [GitHub release](https://github.com/bjeanes/heddle/releases) has a
binary for macOS arm64 (`darwin-arm64`), x86_64 Linux (`linux-amd64`) and
arm64 Linux (`linux-arm64`). So far, the only release is the
[`edge`](https://github.com/bjeanes/heddle/releases/tag/edge) prerelease,
which is rebuilt from every push to `main`. For tagged releases and Nix, see
[docs/installing.md](docs/installing.md).

Use `curl` rather than your browser if you're on macOS. The macOS binary isn't
signed, and browsers mark what they download as quarantined. macOS then
refuses to run it, saying that Apple could not verify `heddle` is free of
malware. curl doesn't set that flag. If you've already downloaded it through a
browser, clear the flag with `xattr -d com.apple.quarantine heddle`.

Since the `edge` archives are named for each commit, such as
`heddle-e448ed6-darwin-arm64.tar.gz`, this finds yours through GitHub's API
and unpacks the `heddle` binary into the current directory. Set `platform` to
`darwin-arm64`, `linux-amd64` or `linux-arm64` first:

```sh
platform=darwin-arm64
curl -fsSL https://api.github.com/repos/bjeanes/heddle/releases/tags/edge \
  | grep -o "https://[^\"]*-$platform\.tar\.gz" \
  | xargs curl -fL \
  | tar -xz heddle
```

## Quick start

Heddle looks for `.heddle.toml` at the root of the workspace your editor opens.
`heddle init` writes a starter one, with every option commented out, to the
directory you give it, or else to the current directory.
Its `servers`, `scopes` and `runners` tables hold the server types, scopes and
runners that [How it fits together](#how-it-fits-together) describes. Heddle
reads the config once, when the client sends `initialize`. After you change
it, restart Heddle from your editor, or restart the editor.

At a minimum, you name a server type, the files it handles, and how to start
it:

```toml
[servers.ruby-lsp]
languages = ["ruby"]
boot = { command = ["bundle", "exec", "ruby-lsp"] }
```

With nothing else, Heddle runs the server's command on your machine, for the
whole repo. To run it differently for the files under a directory, such as in a
container, give it a scope, and a runner to start it there. Once a scope names
a server type, the server type runs only where scopes name it. For one Ruby
service in Compose, that looks like this:

```toml
[servers.ruby-lsp]
languages = ["ruby"]
boot = { command = ["bundle", "exec", "ruby-lsp"] }

[scopes."services/api"]
# Run it with the runner below in the `api` service, which mounts services/api
# at /app.
ruby-lsp = { runner = "compose", service = "api", paths = { "services/api" = "/app" } }

# This runner starts ruby-lsp with `docker compose exec`, in the scope's service.
[runners.compose]
defaults = { compose = ["docker", "compose"] }
start = ["{cfg:compose}", "exec", "-T", "--workdir", "{server:scope}", "{cfg:service}", "{cfg:command}"]
read = ["{cfg:compose}", "exec", "-T", "{cfg:service}", "cat", "{read:file}"]
```

A `{cfg:NAME}` placeholder takes the value of the key `NAME`, whether it's set
in the scope, in the server type's `boot`, or in the runner's `defaults`.
[docs/runners.md](docs/runners.md) covers what goes in a runner, and has
[more to copy](docs/runners.md#example-runners).

Since Heddle doesn't start containers itself, bring them up first with
`docker compose up --detach`. If a service isn't running when you open one of
its files, its backend fails to start. Heddle then tells you, and tries again
the next time you open one of that service's files. A runner can also bring
the containers up for you, with a [`prepare`](docs/runners.md) command.
Heddle doesn't stop what `prepare` starts, as
[docs/known-issues.md](docs/known-issues.md#starting-stopping-and-failures)
notes.

To check a config, run `heddle check` from the repo root, or give it the
root as an argument. It prints the config's errors and warnings, and exits
non-zero if there are any errors. Otherwise, it lists the scopes each server
type runs in:

```
No errors in /home/you/shop/.heddle.toml.
Each server type runs in these scopes:
  ruby-lsp: services/api
```

To see what each scope ends up with, run `heddle config`, as
[docs/configuring.md](docs/configuring.md#seeing-what-a-scope-ends-up-with)
describes.

For more, see the examples:

- [`examples/ruby-compose`](examples/ruby-compose) is a single Ruby service.
- [`examples/monorepo`](examples/monorepo) has two Ruby services with their
  own bundles, plus RuboCop in a separate `lints` service that checks the
  whole repo.

## Editors

To your editor, Heddle is one language server, run as `heddle`. Whichever
editor you use, turn off its usual servers for the languages Heddle covers in
that repo. Otherwise, you'll get answers from both, such as two sets of
diagnostics.

- **Neovim.** The repo is also a Neovim plugin. Its `setup()` starts Heddle in
  any repo with a `.heddle.toml`, and stops your other servers from starting
  for the languages Heddle serves there. [docs/neovim.md](docs/neovim.md)
  covers installing it, including with Nix, and
  [trying it on an example](docs/neovim.md#trying-it-on-an-example).
- **Claude Code.** The repo is also a plugin marketplace. Install the plugin
  with `/plugin marketplace add bjeanes/heddle`, then
  `/plugin install heddle@heddle`. Enable it only in repos with a config, as
  [docs/claude-code.md](docs/claude-code.md) describes.
- **VS Code** needs a third-party extension to run Heddle, such as Simple LSP
  Client, as [VS Code](docs/editors.md#vs-code) describes.
- **Any other editor** that can run a language server as a command can run
  Heddle, as [Any editor](docs/editors.md#any-editor) describes.
- **Other agents** can reach Heddle through an MCP bridge, as
  [Agents, through an MCP bridge](docs/editors.md#agents-through-an-mcp-bridge)
  describes.

## Documentation

- [docs/installing.md](docs/installing.md) covers tagged releases, and
  installing with Nix.
- [docs/configuring.md](docs/configuring.md) covers every key in the config,
  including shared code, the cache of fetched files, and keeping the config
  outside the repo.
- [docs/runners.md](docs/runners.md) covers writing a runner, and has example
  runners for Compose and Docker.
- [docs/cli.md](docs/cli.md) covers each of `heddle`'s subcommands and flags,
  including `--eager` and tracing messages.
- [docs/neovim.md](docs/neovim.md), [docs/claude-code.md](docs/claude-code.md)
  and [docs/editors.md](docs/editors.md) cover setting up each editor.
- [docs/known-issues.md](docs/known-issues.md) lists the gaps we know about.
- [CONTRIBUTING.md](CONTRIBUTING.md) covers building and testing Heddle.

[KICKOFF.md](KICKOFF.md) covers why it exists and
[DESIGN.md](DESIGN.md) covers how it works.
[docs/adr](docs/adr/README.md) records the decisions behind it, and what else
was considered.

## Licence

Heddle is available under the [Mozilla Public License 2.0](LICENSE).
The Neovim module, lua/heddle.lua, is under the [MIT License](LICENSE-MIT)
instead, so you can copy it into your own Neovim config.
