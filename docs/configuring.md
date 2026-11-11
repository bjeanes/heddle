# Configuring Heddle

[Heddle](../README.md) is a language server that runs a repo's real language
servers behind it, wherever each one needs to run. It reads which servers to
run, and how, from `.heddle.toml` at the repo root.

This covers every key in the tables that
[Configuring a repo](../README.md#configuring-a-repo) introduces.

## Server types and scopes

A server type matches a file by the language ID your editor sends when it
opens the file, by a glob on the file's path from the repo root, or by both.
When several server types handle a file and a request needs a single answer,
the one with the highest `priority` answers. A tie goes to the name that sorts
first.

A scope is a directory relative to the repo root, with `.` for the root itself.
It lists the server types it starts and how to start each one. For each server
type that matches a file, Heddle uses the deepest scope that contains the
file and lists that server type, such as `services/api` over `.`. Since Heddle
picks a scope for each server type separately, one file can get ruby-lsp from
`services/api` and RuboCop from `.`. If scopes list a server type but the
file isn't under any of them, that server type doesn't handle it.

A server type that no scope lists runs across the whole repo, as though the
`.` scope listed it with no values of its own. Once any scope lists it, it
runs only where scopes list it. `heddle check` prints the scopes each server
type runs in, marking one that runs across the repo for that reason. Heddle
doesn't warn you when a file doesn't match any of your server types, though.
You just won't get any language features in it.

`also` is the one exception to the deepest scope. A scope that lists a
directory under `also` handles its files too, alongside the deepest scope that
contains them, as [Shared code](#shared-code) describes. One server type can
then have several backends for a file. In that case, a request that wants one
answer goes through two steps. First, `priority` picks the server type, as above.
Then, among that server type's backends for the file, the one whose scope
sorts first alphabetically answers.

Heddle lays a scope's values over the server type's `boot` table, one key
at a time. That lets you give the server's command once, on the server type,
and only say where it runs in each scope. Three keys in the result belong to Heddle.
`runner` names the runner to use. Without one, Heddle runs `command`
directly, on your machine. `paths` maps directories in the repo to the
absolute directories the server sees, such as where a container mounts them.
`also` lists directories outside the scope for the server to handle too, as
[Shared code](#shared-code) describes. Every other key, `command` included,
is a value for the runner's templates.

Setting a key to `false` unsets it, since TOML has no null. Say the server
type's `boot` runs it in Compose with `paths = { "." = "/srv" }`. A scope that
runs it on your machine instead, with `runner = false`, needs `paths = false`
as well. Otherwise, Heddle would still translate its paths to `/srv`. In the
same way, a `false` in `boot` unsets a value from the runner's `defaults`.
`heddle config` prints what each scope ends up with, and where each of its
values came from.

<!-- example: full config -->
```toml
[servers.ruby-lsp]                       # a server type, named as you like
languages = ["ruby"]                     # optional if globs is given
globs = ["**/Gemfile", "**/*.rake"]      # optional if languages is given
priority = 10                            # optional, defaults to 0

[servers.ruby-lsp.boot]                  # optional, defaults to empty
runner = "compose"                       # optional, here or in each scope
command = ["bundle", "exec", "ruby-lsp"] # a value for the runner

[servers.rubocop]
languages = ["ruby"]
boot = { command = ["rubocop", "--lsp"] }

[scopes."services/api".ruby-lsp]         # starts ruby-lsp under services/api
service = "api"                          # a value for the runner, which compose requires
paths = { "services/api" = "/app" }      # optional, defaults to the runner's, or else each path as itself

[scopes."services/legacy".ruby-lsp]
runner = false                           # unsets the server type's runner, to run on your machine
command = ["ruby-lsp"]                   # replaces the server type's command

[scopes."."]                             # the repo root, as a catch-all
rubocop = { runner = "compose", service = "lints", paths = { "." = "/src" } }

[runners.compose]                        # a runner, named as you like
defaults = { compose = ["docker", "compose"] }
start = ["{cfg:compose}", "exec", "-T", "--workdir", "{server:scope}", "{cfg:service}", "{cfg:command}"]
read = ["{cfg:compose}", "exec", "-T", "{cfg:service}", "cat", "{read:file}"]

[cache]                                  # optional, defaults to the system's temp directory
xdg = true                               # or env = "VAR", or path = "/absolute/dir" or "dir/beside/the/config"

[trace]                                  # optional, defaults to no trace
path = "heddle-trace.jsonl"              # or "/absolute/file"
```

With this config, a Ruby file under `services/api` gets ruby-lsp in the `api`
service and RuboCop in the `lints` service.

## Shared code

A directory that several services use, such as a gem kept in the repo, often
sits outside every service's scope. Since the deepest scope that contains a
file wins, no scope's ruby-lsp would handle its files. `also` lists
directories, relative to the repo root, whose files a scope's backend handles
as well as its own. Its `paths` have to cover them, if it has any:

<!-- example: shared code -->
```toml
[scopes."services/orders".ruby-lsp]
service = "orders"
paths = { "services/orders" = "/app", "shared/analytics" = "/shared/analytics" }
also = ["shared/analytics"]

[scopes."services/billing".ruby-lsp]
service = "billing"
paths = { "services/billing" = "/app", "shared/analytics" = "/shared/analytics" }
also = ["shared/analytics"]
```

Added to the config above, a file under `shared/analytics` goes to both
backends. A request that wants one answer, such as hover or rename, goes to the
first of them by scope, which is `services/billing`. Requests whose answers are
combined go to both. When both report the same diagnostic, you see it once.
`heddle check` lists each scope's `also` beside it.

## Seeing what a scope ends up with

To see what a scope ends up with once its values are layered over the server
type's `boot` table and its runner's `defaults`, run `heddle config`. It takes
the same argument as `heddle check` and prints the config as TOML, with a
comment on each of a scope's values saying where it came from. For the Compose
example in [Configuring a repo](../README.md#configuring-a-repo), its scope
comes out as:

```toml
[scopes."services/api".ruby-lsp]
runner = "compose"                        # scopes."services/api".ruby-lsp (line 8)
command = ["bundle", "exec", "ruby-lsp"]  # servers.ruby-lsp.boot (line 3)
compose = ["docker", "compose"]           # runners.compose.defaults (line 12)
paths = { "services/api" = "/app" }       # scopes."services/api".ruby-lsp (line 8)
service = "api"                           # scopes."services/api".ruby-lsp (line 8)
```

The output is a config in its own right, which loads to the same thing.

`heddle languages` takes the same argument and prints which languages the
config covers, as JSON such as `{"languages":["ruby"]}`.

## Paths and fetched files

A server only knows a file by its path where the server runs. With the `paths`
from [the first example](../README.md#configuring-a-repo),
`services/api/lib/greeting.rb` is `/app/lib/greeting.rb` in the `api`
container. Heddle translates the paths in every message between the client and
a server through the scope's `paths`, in both directions. The client and the
server then each see paths that exist for them.

When a server points you at a file that `paths` doesn't cover, such as an
installed gem, there's nothing on your machine for the editor to open. Before
Heddle passes the server's answer on, it copies the file out with the runner's
`read`, and gives the client the copy's path instead. Without a `read`, you
can't open those files. Since an edit to a copy would never reach the server,
Heddle makes each copy read-only. A file that a server points you at is only
editable if an entry in `paths` covers it.

Heddle keeps those copies under `<root>/heddle/<repo>/`, where `<root>`
is the system's temp directory (`TMPDIR`) unless the `cache` table says
otherwise. `<repo>` is the repo directory's name and a hash of its path, which
keeps apart the caches of repos sharing a root. Under it, each copy is at
`<server type>/<scope>/=/<path on the server>`, such as
`ruby-lsp/services/api/=/usr/lib/ruby/set.rb`. Each server refreshes a file
the first time it needs it after starting. A stale copy therefore only lasts
until then.

`cache` takes one of three keys:

- `xdg = true` follows the [XDG Base Directory spec](https://specifications.freedesktop.org/basedir-spec/latest/). The root is
  `XDG_CACHE_HOME` if it's set to an absolute path, and `~/.cache` otherwise.
  It works the same on every OS, macOS included. If `HOME` isn't usable
  either, Heddle warns you and uses the temp directory.
- `env` names an environment variable that holds the root. If the variable is
  unset, empty or a relative path, Heddle warns you and uses the temp
  directory.
- `path` gives the root, either absolute or relative to the directory holding
  the config. As `~` isn't expanded, use `xdg` or `env` for a directory in your
  home.

Each choice has its trade-offs:

- **The temp directory** needs no setup, and the OS clears it from time to
  time. However, some tools point `TMPDIR` at a new directory for each shell,
  such as `nix develop`. An editor started from one of those shells starts a
  new cache each time and leaves the old ones behind.
- **`xdg = true`** is the one I'd recommend, since it stays put across shells
  and needs no setup on anyone's machine. That makes it a good fit for a config
  the whole team shares. Nothing sweeps it, though. Since Heddle only copies
  files that servers point you at, and replaces each copy rather than adding
  another, it stays small. However, it does stay.
- **An environment variable** suits a root that differs from machine to
  machine. Everyone who uses the config has to set it where their editor will
  inherit it, or Heddle will warn and use the temp directory.
- **An absolute path** is the same for everyone who uses the config. That's
  awkward in a config checked into the repo, since machines lay out their
  directories differently.
- **A path in the repo** needs an entry in `.gitignore`. Since it's inside the
  repo, tools that search or watch the repo will see it too, unless they
  ignore it.

## Using a config from elsewhere

If you can't commit a config to the repo, or want one config for several
checkouts, keep it anywhere and pass it as `--config FILE` to `serve`, `check`,
`config` or `languages`. Setting `HEDDLE_CONFIG=FILE` in Heddle's environment
does the same. If you give both, `--config` wins. A relative FILE is relative
to the current directory.

Heddle still takes the repo from the editor or the command line. For `serve`,
that's the first workspace root the editor names, or else the current
directory. For `check`, `config` and `languages`, it's DIR. Scopes and
`paths` stay relative to the repo root. A relative path in the config's `cache`
or `trace` table is relative to FILE's own directory, though.

If FILE doesn't exist, Heddle won't fall back to the repo's `.heddle.toml`.
Instead, `check`, `config` and `languages` print an error naming FILE and
exit 1. `serve` fails the editor's `initialize` request with the same error.
