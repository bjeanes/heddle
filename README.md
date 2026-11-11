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

[KICKOFF.md](KICKOFF.md) covers why it exists and
[DESIGN.md](DESIGN.md) covers how it works.
[docs/adr](docs/adr/README.md) records the decisions behind it, and what else
was considered.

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
[Starting servers eagerly](#starting-servers-eagerly) covers.

Each client starts a Heddle process of its own. Each process starts its own
backends, which it doesn't share with any other Heddle process. Say your editor
and Claude Code both have the same repo open, and both have used ruby-lsp in
`services/api`. Two ruby-lsps then run for that scope, one for each client.
With the `docker-run` runner, that also means two containers.

## What it does

- **Routes each file by what it is and where it is.** A file goes to every
  server type whose `languages` or `globs` match it, started in the deepest
  [scope](docs/configuring.md#server-types-and-scopes) that contains the file, such as its
  service's directory.
- **Puts several servers on one file.** Requests that want one answer, such as
  hover, definition and rename, go to the server type with the highest
  `priority`. Heddle combines every server's answers to the rest, such as
  diagnostics, completions, code actions and references.
- **Searches workspace symbols across every server** that's running.
- **Translates paths and fetches files.** When a server points at a file that
  only exists on its side, such as an installed gem, Heddle copies it to
  [the cache](docs/configuring.md#paths-and-fetched-files) for you to open.
- **Runs each LSP command on a backend that offers it**, and lists a command
  once when several backends register it. An LSP command is an action that a
  server offers the client, such as the fix behind a code action.
- **Syncs documents the way each server asks**, with the full text or an
  incremental edit on each change.
- **Starts servers when you first open one of their files**, or all up front
  with [`--eager`](#starting-servers-eagerly).
- **Restarts a backend that fails or stops** the next time you open one of its
  files, and no sooner than 30 s after. Heddle shows you a message saying why,
  and withdraws its diagnostics.
- **Runs servers on your machine, or wherever a command can reach.** A
  [runner](#runners) is a few lines of TOML that start a server somewhere else,
  such as in Compose, Docker, a Nix shell or over SSH. There are
  [examples](#example-runners) for Compose and Docker to copy.
- **Comes with tooling.** `heddle init` writes a starter config, `heddle check`
  checks one, `heddle config` prints what each scope ends up with, and
  `heddle languages` lists the languages it covers. To see every message,
  [trace them](#tracing-messages) to a file.
- **Works with [any editor](#any-editor) that can run a language server as a
  command.** Your editor will still start its usual servers for the same files,
  unless you turn them off. The [Neovim module](#neovim) does that for you. The
  [Claude Code plugin](#claude-code) puts Heddle behind Claude's `LSP` tool.
  VS Code needs [a third-party extension](#vs-code).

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
- **Agents.** Claude Code uses Heddle directly, through [its
  plugin](#claude-code), as the language server behind Claude's `LSP` tool.
  Other agents can reach it through an MCP bridge such as mcp-language-server,
  which starts one server for one workspace. Either way, Heddle is how an agent
  gets every language in the repo through that one server. Since
  `heddle serve --eager` starts every server up front, workspace symbol search
  works from the agent's first request.
- **A containerised or remote toolchain, even for one service.** The app runs
  in Docker, in a Nix shell or over SSH, while your editor stays on the host.
  You write a runner that wraps the server's command, such as
  `docker compose exec`, `nix develop --command` or `ssh`.
  Since Heddle maps paths between the two sides and fetches files that only
  exist on the server's side, go-to-definition keeps working inside your
  installed packages.
- **Pinned versions.** Each server runs from the project's own bundle or
  environment. You get the versions the project pins, instead of whatever
  happens to be installed globally.

## Why you might not

- **It's brand new.** Heddle is an early prototype. So far it has only been
  tried with ruby-lsp and RuboCop running in Docker Compose on macOS, from
  Neovim 0.12, from VS Code 1.143 through Simple LSP Client, from Claude Code's
  `LSP` tool through the plugin, and from the session driver in `dev/`. Expect
  rough edges.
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
which is rebuilt from every push to `main`.

Use `curl` rather than your browser if you're on macOS. The macOS binary isn't
signed, and browsers mark what they download as quarantined. macOS then
refuses to run it, saying that Apple could not verify `heddle` is free of
malware. curl doesn't set that flag. If you've already downloaded it through a
browser, clear the flag with `xattr -d com.apple.quarantine heddle`.

The `edge` archives are named for the commit, as `git describe` gives it, such
as `heddle-e448ed6-darwin-arm64.tar.gz`. Since the name changes with every
build, there's no fixed URL to download. Instead, this asks GitHub's API for
the release's files, picks out the one for your platform, and unpacks the
`heddle` binary into the current directory. Set `platform` to `darwin-arm64`,
`linux-amd64` or `linux-arm64` first:

```sh
platform=darwin-arm64
curl -fsSL https://api.github.com/repos/bjeanes/heddle/releases/tags/edge \
  | grep -o "https://[^\"]*-$platform\.tar\.gz" \
  | xargs curl -fL \
  | tar -xz heddle
```

There aren't any tagged releases yet. Once there are, each will name its
archives for the version, so you'll be able to write the link out yourself. For
a tag `vX.Y.Z`, the macOS archive will be at
`https://github.com/bjeanes/heddle/releases/download/vX.Y.Z/heddle-vX.Y.Z-darwin-arm64.tar.gz`.
For any release, you can also copy the archive's link from the release page and
run `curl -fL <link> | tar -xz heddle`. Naming `heddle` unpacks just the
binary. The archive also holds Heddle's licence and the notices for the
software it bundles.

With Nix, you can build Heddle from the flake instead, on aarch64 macOS or on
aarch64 or x86_64 Linux. To run it without installing it, use
`nix run github:bjeanes/heddle`, or `nix run .#heddle` from a checkout. Put
Heddle's arguments after `--`, as in `nix run github:bjeanes/heddle -- help`.
To install it from your own flake, add
`inputs.heddle.url = "github:bjeanes/heddle";` to its inputs. Then add
`heddle.packages.${pkgs.stdenv.hostPlatform.system}.heddle` to your packages,
such as `home.packages` with home-manager.

## Building it

To build it yourself, you need Nix with flakes. The dev shell provides Jolt,
for aarch64 macOS and for aarch64 and x86_64 Linux.

```sh
nix develop
jolt build -m heddle.main -o out/heddle
```

That writes a single binary to `out/heddle`. Put it on your `PATH`,
or point your editor at it directly.

To build it and install it in one go, run `nix profile install .#heddle` from
the repo root. That adds it to your Nix profile as `heddle`. After you pull
new changes, `nix profile upgrade heddle` rebuilds it from the checkout as it
stands then.

## Configuring a repo

Heddle looks for `.heddle.toml` at the root of the workspace your
editor opens, unless you [give it a config from elsewhere](docs/configuring.md#using-a-config-from-elsewhere).
It reads the config once, when the client sends `initialize`. After you change
it, restart Heddle from your editor, or restart the editor.

The config has a table each for the server types, scopes and runners that
[How it fits together](#how-it-fits-together) describes, named `servers`,
`scopes` and `runners`. To run servers directly on your machine, you don't
need `runners`. Since Heddle doesn't come with any runners, you write one to
run servers in Compose, for instance, in a few lines of TOML, or copy one from
[Example runners](#example-runners). Two optional tables, `cache` and `trace`,
say where to keep [copies of files from the servers](docs/configuring.md#paths-and-fetched-files)
and which file to [trace messages](#tracing-messages) to.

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
in the scope, in the server type's `boot`, or in the runner's `defaults`. Any
key works, apart from the three that
[belong to Heddle](docs/configuring.md#server-types-and-scopes). `compose` is an ordinary value
like `service`, which the runner gives a default. Sharing the runner's name
doesn't make it special.

[Runners](#runners) covers what goes in one.
[Example runners](#example-runners) has more to copy.

Since Heddle doesn't start containers itself, bring them up first with
`docker compose up --detach`. If a service isn't running when you open one of
its files, its backend fails to start. Heddle then tells you and tries again
later, as it does for [any backend that fails](#what-it-does).

Instead of bringing the containers up yourself, you can give the runner a
[`prepare`](#runners) that runs `docker compose up --detach` for you. Heddle
doesn't stop what `prepare` starts, though, as
[KNOWN-ISSUES.md](KNOWN-ISSUES.md#starting-stopping-and-failures) notes.

To check a config, run `heddle check` from the repo root, or give it the
root as an argument. It prints the config's errors and warnings, and exits
non-zero if there are any errors. Otherwise, it lists the scopes each server
type runs in:

```
No errors in /home/you/shop/.heddle.toml.
Each server type runs in these scopes:
  ruby-lsp: services/api
```

[Seeing what a scope ends up with](docs/configuring.md#seeing-what-a-scope-ends-up-with)
covers `heddle config` and `heddle languages`.

For more, see the examples:

- [`examples/ruby-compose`](examples/ruby-compose) is a single Ruby service.
- [`examples/monorepo`](examples/monorepo) has two Ruby services with their
  own bundles, plus RuboCop in a separate `lints` service that checks the
  whole repo.

To try an example in Neovim without changing your own setup, run these from
the root of a checkout. They bring up the example's containers, then open it
with the flake's `nvim-with-heddle` package:

```sh
docker compose --project-directory examples/monorepo up --detach
nix run .#nvim-with-heddle -- examples/monorepo
```

That opens Neovim in the example's directory, with Heddle's plugin set up and
none of your own config or plugins. Its config,
[`examples/neovim/init.lua`](examples/neovim/init.lua), shows how little
Neovim needs to use Heddle. Open a Ruby file, such as
`services/api/lib/greeting.rb`, to start Heddle. This Neovim keeps its
history and logs apart from your usual Neovim's, in directories such as
`~/.local/state/nvim-with-heddle`.

[docs/configuring.md](docs/configuring.md) covers every key.

## Running it

```
heddle [serve] [--eager] [--trace FILE] [--config FILE] [SERVER-TYPE...]
heddle languages [--config FILE] [DIR [SERVER-TYPE...]]
heddle check [--config FILE] [DIR]
heddle config [--config FILE] [DIR]
heddle init [DIR]
heddle help
```

Editors and bridges run `heddle` on its own, or with `--eager`. Either
way, it's short for `heddle serve`, which speaks LSP over stdin and
stdout and serves every server type in the config. To serve only some of them,
name them after `serve`, as in `heddle serve ruby-lsp rubocop`. Without
the `serve`, a name would be taken for one of Heddle's subcommands, such as
`check`. Given server types after its directory, `languages` only prints the
languages of those. If one of them isn't in the config, `languages` fails,
whereas `serve` warns once the editor connects and serves the rest.

If there's no `.heddle.toml`, `serve` fails the editor's `initialize` request
with an error saying where it looked. If the config is invalid, or has no
server types, `serve` still answers the editor, shows it a message saying
what's wrong, and serves nothing. Run by hand at a terminal, though, it prints
the problem to stderr and exits 1 instead of waiting on stdin. It does the same
there if none of the server types named after `serve` is in the config.

`heddle init` writes a starter `.heddle.toml` to the root of DIR. It walks
through a server type, a scope in a Compose service with a runner for it, a
scope on the host, a runner that starts a container, the cache, and tracing,
all commented out. Its notes start with `## ` and its examples with `# `.
Uncomment what you need, then run `heddle check`. If there's already a config
there, `init` leaves it alone and exits 1.

`heddle help` prints the usage to stdout and exits 0. Any other command
line it can't make sense of prints the problem and the usage to stderr, and
exits 2.

To keep the config outside the repo, see
[Using a config from elsewhere](docs/configuring.md#using-a-config-from-elsewhere).

### Tracing messages

When a client doesn't behave as you expect, it helps to see exactly what it
sends. `heddle serve --trace FILE` appends every LSP message to FILE. That
covers what the client sends Heddle, what Heddle sends the client, and what
Heddle sends each server or receives from it. Messages to and from a server
have paths as the server sees them. Setting `HEDDLE_TRACE=FILE` in Heddle's
environment does the same, for clients whose settings make arguments awkward.

Each line of FILE is a JSON object with the `time` in milliseconds since the
epoch, the `message`, and who it came `from` or went `to`. That's either
`client` or a backend's ID, such as `heddle-1a2b3c4d`. A backend's lines also
give its `serverType` and `scope`. For example, to list what the client sent,
or everything exchanged with `ruby-lsp`:

```sh
jq -c 'select(.from == "client") | [.time, .message.method, .message.id]' trace.jsonl
jq -c 'select(.serverType == "ruby-lsp")' trace.jsonl
```

If Heddle can't write to FILE, it says so once on stderr and goes on serving
without a trace.

To trace a project without changing how its clients start Heddle, name the
file in the config's `trace` table instead:

```toml
[trace]
path = "heddle-trace.jsonl"              # absolute, or relative to the config's directory
```

Since Heddle only reads the config when the client sends `initialize`, the
trace starts with that `initialize`. `--trace` and `HEDDLE_TRACE` override the
config.

## Starting servers eagerly

By default, Heddle starts each server the first time you open one of its
files. That keeps an editor from starting every container's server when you
only open one file. However, until then, Heddle can't tell the client
about that server's features, and workspace symbol search doesn't cover it.

`heddle --eager` (or `heddle serve --eager ruby-lsp`, naming
server types as usual) starts every server in the config as soon as the client
connects, and waits up to 30 s for them before finishing its handshake. The
client then learns every feature and LSP command up front. Use it for agents,
and for clients that only use what a server announces at startup. A server that
takes longer joins when it's ready, as it would without the flag. A server
that fails to start is reported as usual, and starts again the next time you
open one of its files.

## Runners

A runner is a set of command templates. Each template is a list of arguments,
which Heddle runs directly, without a shell. Every template runs with the
scope's directory as its working directory.

- `start` starts the server, which then speaks LSP over its stdin and stdout.
  Every runner needs one. Heddle runs it the first time you open a file the
  backend handles.
- `prepare` is optional. If the runner has one, Heddle runs it to
  completion before each `start`, for example to start a container for the
  server to run in. If it fails, the backend doesn't start. A backend has
  120 s to start, which covers `prepare` as well as the server answering
  `initialize`, so `prepare` can't take all of it.
- `read` is optional. It prints a file from the server's side. Heddle runs it
  when a server points you at a file that `paths` doesn't cover, and keeps
  what it prints in [the cache](docs/configuring.md#paths-and-fetched-files) for you to open.
  Each `read` has 10 s to finish.
- `defaults` is optional. It gives values for the templates. Heddle lays
  the server type's `boot` table over them, then the scope's values, one key at
  a time. Either can override a default, or unset it with `false`. `defaults`
  can also give `paths`, which the boot config can override or unset in the
  same way.

Templates draw on values through placeholders:

| Placeholder          | Value                                                            |
| -------------------- | ---------------------------------------------------------------- |
| `{cfg:NAME}`         | `NAME` from the scope, else `boot`, else the runner's `defaults` |
| `{client:repo}`      | the repo root, as a path on your machine                         |
| `{client:scope}`     | the scope's directory, as a path on your machine                 |
| `{server:scope}`     | the scope's directory, as the server sees it                     |
| `{read:file}`        | the file to print, as the server sees it (only in `read`)        |
| `{proxy:backend_id}` | an ID unique to the backend, safe as a container name            |

The part before the colon, its namespace, says whose value it is, or whose
view of a path. A `client:` path is the path as the client sees it, on your
machine. A `server:` path is the path as the server sees it. `proxy:` means
Heddle, which makes up its values, such as the backend's ID. A `read:` value
belongs to the `read` template, which is the only one that can use it.

A `{cfg:…}` value can be a string or a list of strings. The other placeholders
are always a single string. Since there's no shell to split a string into
words, a list is how you pass several arguments. A list has to make up a whole argument
of the template, and its items become separate arguments. An empty list leaves
the argument out. A `{cfg:…}` value can itself use the other placeholders, as
in `"{client:repo}:/src"`, though not another `{cfg:…}`.

When Heddle loads the config, it checks every scope against its runner. It
reports a value the runner needs but nobody gives, an unknown placeholder, or
`paths` that don't cover the scope's directory or a directory in its `also`. It
warns about a value that the runner's templates never use, which is often a
misspelt key.

`prepare` is for anything that has to be in place before the server can start.
The `docker-run` runner in [Example runners](#example-runners) makes the server
the container's main process. If you'd rather start the container first and run
the server inside it, add a runner whose `prepare` starts the container, and
name it from a scope:

<!-- example: custom runner -->
```toml
[runners.docker-detached]                        # a runner, named as you like
defaults = { args = [] }                         # optional
prepare = ["docker", "run", "--rm", "--detach", "--name", "{proxy:backend_id}", "{cfg:args}", "{cfg:image}", "sleep", "infinity"]
start = ["docker", "exec", "--interactive", "--workdir", "{server:scope}", "{proxy:backend_id}", "{cfg:command}"]
read = ["docker", "exec", "{proxy:backend_id}", "cat", "{read:file}"]

[scopes."tools/cli".ruby-lsp]
runner = "docker-detached"
image = "ruby:3.3"
args = ["--volume", "{client:repo}:/src"]
paths = { "." = "/src" }
```

Added to the
[full example](docs/configuring.md#server-types-and-scopes), this starts a `ruby:3.3` container with the repo
mounted at `/src`, then runs `bundle exec ruby-lsp` in it from
`/src/tools/cli`. Since `docker run --detach` returns once the container has
started, the container is ready by the time `start` runs.

Heddle doesn't stop the container afterwards, though. When the backend exits,
the container keeps running until you `docker stop` it. Only then does `--rm`
remove it. [KNOWN-ISSUES.md](KNOWN-ISSUES.md#starting-stopping-and-failures)
mentions a `stop` template, pinned for later, that would cover this.

A runner is also a place to say things once that every scope using it shares.
Where a Compose project mounts the repo is a fact about that project, for
instance. A runner for the project can give its compose file and its `paths`
in `defaults`, which leaves each scope to name only its service:

<!-- example: runner defaults -->
```toml
[runners.dev]                                    # the project in dev/compose.yml
defaults = { compose = ["docker", "compose", "--file", "dev/compose.yml"], paths = { "." = "/src" } }
start = ["{cfg:compose}", "exec", "-T", "--workdir", "{server:scope}", "{cfg:service}", "{cfg:command}"]
read = ["{cfg:compose}", "exec", "-T", "{cfg:service}", "cat", "{read:file}"]

[scopes."services/api".ruby-lsp]
runner = "dev"
service = "api"

[scopes."services/billing".ruby-lsp]
runner = "dev"
service = "billing"
```

A scope that uses another runner, or none, doesn't get these `paths`, since
only the defaults of the runner a scope uses apply to it. A `runner` in
`defaults` has no effect.

### Example runners

These runners start servers in Compose and Docker. Copy the ones you need into
your config, under whatever names you like. To run a server on your machine,
leave out `runner` instead.

<!-- example: runners -->
```toml
[runners.compose]
defaults = { compose = ["docker", "compose"] }
start = ["{cfg:compose}", "exec", "-T", "--workdir", "{server:scope}", "{cfg:service}", "{cfg:command}"]
read = ["{cfg:compose}", "exec", "-T", "{cfg:service}", "cat", "{read:file}"]

[runners.docker-exec]
start = ["docker", "exec", "--interactive", "--workdir", "{server:scope}", "{cfg:container}", "{cfg:command}"]
read = ["docker", "exec", "{cfg:container}", "cat", "{read:file}"]

[runners.docker-run]
defaults = { args = [] }
start = ["docker", "run", "--rm", "--interactive", "--name", "{proxy:backend_id}", "{cfg:args}", "--workdir", "{server:scope}", "{cfg:image}", "{cfg:command}"]
read = ["docker", "exec", "{proxy:backend_id}", "cat", "{read:file}"]
```

Every one of them needs a `command`.

- `compose` runs it in a running Compose `service`. Use it if you bring the
  app up with `docker compose up`. To pass Compose flags such as `--file`, set
  `compose`, which defaults to `["docker", "compose"]`.
- `docker-exec` runs it in a running `container`. Use it for a container that
  you start some other way.
- `docker-run` starts a new container from `image` for each backend, and
  removes it when the server exits. Use it if there's an image with the
  toolchain, but nothing running. Since `paths` only translates paths, you
  mount the repo yourself with `args`, as in
  `args = ["--volume", "{client:repo}:/src"]`, repeating what `paths` says.

`docker exec` acts on a container that already exists, which is why
`docker-exec` takes a `container`. `docker run` creates a new one from an
`image` instead. The runner names it after the backend's ID. That lets `read`
find it, and keeps two editors running the same config from fighting over one
name.

## Any editor

Any editor that can run a language server as a command, over its stdin and
stdout, can run Heddle. Configure Heddle in it as a single language server:

- The command is `heddle`, or `heddle --eager` for an editor that only uses
  what a server announces at startup (see
  [Starting servers eagerly](#starting-servers-eagerly)).
- Its languages are the ones `heddle languages` prints for the repo. A server
  type that matches files only by `globs` adds none to that list. Add the
  language IDs of those files yourself.
- The workspace is the repo root. Heddle looks for `.heddle.toml` in the
  workspace roots the editor names, then in the working directory the editor
  started Heddle in. It doesn't look in parent directories.

Then turn off the editor's usual servers for those languages, in that repo.
Otherwise, the editor starts them as well, on your machine, for the same files.
You'd then get answers from both, such as two sets of diagnostics. The
[Neovim module](#neovim) does this for you. In Claude Code, you turn the other
plugins off, as
[Enabling it only where you need it](#enabling-it-only-where-you-need-it)
describes.

### VS Code

VS Code doesn't have a built-in way to run a language server as a command. The
third-party [Simple LSP Client][2] extension can. It's one of several
extensions that can do this. Another may suit you better. I've tried Heddle
through Simple LSP Client with VS Code 1.143. Add Heddle to its
`simpleLspClient.servers` setting, with `cmd` for the command and `filetypes`
for the languages:

```json
{
  "simpleLspClient.servers": {
    "heddle": {
      "cmd": ["heddle"],
      "filetypes": ["ruby"]
    }
  }
}
```

Open the repo root as the workspace folder. Then disable the extensions that
start the usual servers, such as Ruby LSP, for that workspace.

## Neovim

This needs Neovim 0.11 or newer, though I've only tried it with 0.12.6. The
repo is also a Neovim plugin. Install it with your plugin manager, such as
lazy.nvim, pointed at a checkout:

```lua
{
  dir = '/path/to/heddle',
  config = function()
    require('heddle').setup()
  end,
}
```

Or add a checkout to your runtimepath yourself:

```lua
vim.opt.runtimepath:append('/path/to/heddle')
require('heddle').setup()
```

`setup()` adds and enables a Neovim LSP config named `heddle`. Neovim then
starts Heddle only in a repo with a `.heddle.toml`. A fetched file, such as a
gem that go-to-definition led to, belongs to the repo whose Heddle process
fetched it. The module finds that repo from the `.heddle-repo` file in the
copy's cache directory. The copy then shares the repo's client. Your other
servers stay out of it, as they do in the repo.

`setup()` takes these options:

- `cmd` runs Heddle, and defaults to `{ 'heddle' }`. Its first item has to be
  the `heddle` binary itself, rather than a wrapper such as `nix run`, since
  the module runs it with `languages` too.
- `keep` lists other LSP configs, by name, whose servers should start as usual.

Since the module finds a repo by its `.heddle.toml`, it won't start Heddle,
or stop your other servers, in a repo whose config
[lives elsewhere](docs/configuring.md#using-a-config-from-elsewhere). For one of those, write the
Neovim LSP config for Heddle yourself, with `root_markers` that fit the repo
and `--config` in `cmd`.

In a repo with a config, Neovim would otherwise also start your usual servers
for the same files, on the host. To prevent that, the module runs
`heddle languages` (with the program from `cmd`) to ask which languages
Heddle serves, once per repo. If `cmd` names server types after `serve`,
only their languages count.
Then, for a file whose filetype is one of those, it stops any other server
from starting. Your other configs are left alone, as are the same servers
everywhere else. If Heddle can't answer, the module warns once for that
repo and lets your servers start as usual.

Since Neovim has no hook that runs before a server starts, the module does
this by wrapping `vim.lsp.start`.

The module also lets Neovim run backends' code actions and other LSP
commands. Neovim only runs the commands a server lists when it starts, but
Heddle learns them from its backends later. The module sends Heddle any command
that Neovim doesn't run itself.

With `--eager`, Heddle lists every command when it starts, so Neovim can
run them without the module's help. You can then write the LSP config
yourself and skip the module, or keep using the module with
`cmd = { 'heddle', '--eager' }`. Either works. The module still covers
the commands of any server that took longer than 30 s to start.

If you'd rather not install the module, you can leave the host's servers out
with a repo-local `.nvim.lua` instead, using `'exrc'`:

```lua
vim.lsp.enable({ 'ruby_lsp', 'rubocop' }, false)
```

However, that applies to the whole session, and only if Neovim started in that
repo. You'll also need the Neovim LSP config for `heddle` from
[`lua/heddle.lua`](lua/heddle.lua) to run LSP commands.

Heddle logs to stderr, which Neovim writes to its LSP log
(`:lua vim.cmd.edit(vim.lsp.log.get_filename())`).

To check the whole setup against the monorepo example, bring up its
containers and run the smoke script from the repo root:

```sh
docker compose --project-directory examples/monorepo up --detach
nvim --clean --headless -l dev/nvim-smoke.lua out/heddle
```

If your `nvim` is wrapped by Nix with plugins, it loads them even under
`--clean`. Run the unwrapped binary instead if a plugin gets in the way.

[`test/nvim/fetched.lua`](test/nvim/fetched.lua) checks that Neovim keeps using
Heddle in the copies of fetched files, with a fake backend and no containers.
`nix flake check` runs it with the `nvim-with-heddle` package. To run it by
hand:

```sh
nix run .#nvim-with-heddle -- --headless -l test/nvim/fetched.lua
```

### Installing the module with Nix

The flake's `packages.<system>.vim-plugin` output is the module, built as a
Neovim plugin. Add Heddle to your flake's inputs:

```nix
inputs.heddle.url = "github:bjeanes/heddle";
```

Then add the plugin to Neovim. With home-manager, where `heddle` is that
input, that looks like this:

```nix
programs.neovim.plugins = [
  {
    plugin = heddle.packages.${pkgs.stdenv.hostPlatform.system}.vim-plugin;
    type = "lua";
    config = "require('heddle').setup()";
  }
];
```

With nixvim, add it to `extraPlugins` and call `setup` from `extraConfigLua`:

```nix
programs.nixvim = {
  extraPlugins = [ heddle.packages.${pkgs.stdenv.hostPlatform.system}.vim-plugin ];
  extraConfigLua = "require('heddle').setup()";
};
```

The flake also has an overlay, `heddle.overlays.default`, which adds the
plugin to nixpkgs as `vimPlugins.heddle` and the binary as `heddle`.

Unlike a plugin installed some other way, the plugin that the flake builds
runs the `heddle` binary that the flake builds too. That means you don't need
`heddle` on your `PATH`. If you pass `cmd` to `setup`, the plugin runs that
instead. For example, `cmd = { 'heddle' }` goes back to the `heddle` on your
`PATH`.

Since Heddle isn't in any binary cache, installing the plugin this way builds
Heddle on your machine too. If you already have `heddle` on your `PATH`, such
as from a release binary, you can skip that build. Use
`vim-plugin.override { heddle = null; }` in place of `vim-plugin`, or
`vimPlugins.heddle.override { heddle = null; }` with the overlay. That plugin
runs the `heddle` on your `PATH`.

## Claude Code

Claude Code talks to language servers through plugins. The repo is a
marketplace with one plugin in it, which runs `heddle serve --eager`. Add the
marketplace from GitHub, or give the path to a checkout in place of
`bjeanes/heddle`. Then install the plugin from it:

```
/plugin marketplace add bjeanes/heddle
/plugin install heddle@heddle
```

Claude Code copies the plugin into its own cache when you install it. If you
change the plugin, run `/plugin marketplace update heddle` and install it
again. You can also load it straight from a checkout with
`claude --plugin-dir /path/to/heddle/claude-code`, unless your organisation's
managed settings forbid it.

The plugin gives Claude its `LSP` tool, for definitions, references, hover,
symbols and the like. Claude also sees the servers' diagnostics after each
edit.

### Enabling it only where you need it

The plugin claims about 40 file extensions. Claude Code gives each extension
to the first plugin that registers it. Since Heddle fails `initialize` in a
repo without a `.heddle.toml`, a plugin enabled everywhere takes those files
from your other language servers and then serves nothing. Instead, turn it off
in your user settings. Then turn it on in `.claude/settings.local.json` in each
repo that has a config. Turn off any plugin that covers the same files there
too, such as the official ruby-lsp plugin:

```json
{
  "enabledPlugins": {
    "heddle@heddle": true,
    "ruby-lsp@claude-plugins-official": false
  }
}
```

If you leave the other plugin on, `/plugin` shows an error such as `LSP server
"heddle" is not used for .rb files`.

For a repo whose config [lives elsewhere](docs/configuring.md#using-a-config-from-elsewhere), try
setting `HEDDLE_CONFIG` in the environment you start Claude Code from, as in
`HEDDLE_CONFIG=~/configs/shop.toml claude`. I expect Heddle to inherit it from
Claude Code, but I haven't confirmed that.

Because of `--eager`, workspace symbol search covers every service from the
start. However, Heddle waits up to 30 s for the backends before it answers
`initialize`. Until then, Claude Code reports that Heddle is starting.

### Letting Claude open cached files

Claude Code drops go-to-definition results that point into a git-ignored
directory. I confirmed from a [trace](#tracing-messages) that Heddle had
returned the location. Hover still showed it as a link. Since a cache in the
repo has to be ignored, Claude can only follow a server into an installed gem
when [the cache](docs/configuring.md#paths-and-fetched-files) is outside the repo. `xdg = true`
keeps it in `~/.cache/heddle`:

```toml
[cache]
xdg = true
```

Claude also needs permission to read it. I tested this in a session running in
Claude Code's sandbox, with `blockReadsOutsideWorkingDirectories` turned on:

| Settings                                                | Read tool | Bash reads | Bash writes |
| ------------------------------------------------------- | --------- | ---------- | ----------- |
| none                                                    | no        | no         | no          |
| `sandbox.filesystem.allowRead`                          | no        | yes        | no          |
| `allowRead` and a `Read(~/.cache/heddle/**)` allow rule | no        | yes        | no          |
| `allowRead` and `permissions.additionalDirectories`     | yes       | yes        | yes         |

Under `blockReadsOutsideWorkingDirectories`, an allow rule doesn't get the Read
tool past the block. Only a working directory does. Adding the cache to
`permissions.additionalDirectories` in the same settings file, or with
`/add-dir`, makes it one. However, Claude can then write there too. If that
matters to you, either turn the setting off or grant only `allowRead`. With
`allowRead` alone, Claude can still follow a definition into a gem. It has to
open the source through Bash instead of the Read tool.

## Agents, through an MCP bridge

For Claude Code, use [the plugin](#claude-code) instead. Adding Heddle itself
as an MCP server, as in `claude mcp add heddle -- heddle serve`, doesn't work.
MCP is a different protocol from the LSP that Heddle speaks. When I tried it,
Claude Code gave up waiting after 30 s.

For other agents, bridges such as [mcp-language-server][1] give an agent a
language server's tools over MCP. Give it the bare command, which serves every
server type in the config, with `--eager`, and the repo root as the workspace:

```sh
mcp-language-server --workspace /path/to/repo --lsp heddle -- --eager
```

Without `--eager`, workspace symbol search and references across services
find nothing until the agent opens a file in each service.

I haven't tried this with a bridge yet.

## Known limitations

[KNOWN-ISSUES.md](KNOWN-ISSUES.md) lists them all. The ones you're most
likely to run into are:

- Unless you pass `--eager`, backends start when you first open one of their
  files. Until then, workspace symbol search doesn't cover them.
- If a backend stops, it starts again the next time you open one of its
  files, and no sooner than 30 s after it stopped.
- Copies of files fetched from containers are read-only. Nothing cleans them
  up, wherever [the cache](docs/configuring.md#paths-and-fetched-files) keeps them.
- Heddle doesn't have a VS Code extension of its own.
  [Simple LSP Client](#vs-code) can start it, but you have to turn off the
  usual servers yourself.
- The only release is `edge`, built from `main`.

## Licence

Heddle is available under the [Mozilla Public License 2.0](LICENSE).
The Neovim module, lua/heddle.lua, is under the [MIT License](LICENSE-MIT)
instead, so you can copy it into your own Neovim config.

[1]: https://github.com/isaacphi/mcp-language-server
[2]: https://marketplace.visualstudio.com/items?itemName=wdomitrz.simple-lsp-client
