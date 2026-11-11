# Running Heddle

[Heddle](../README.md) is a language server that runs a repo's real language
servers behind it, wherever each one needs to run. Your editor runs the
`heddle` binary, which also has subcommands for writing and checking the
config:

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
[Using a config from elsewhere](configuring.md#using-a-config-from-elsewhere).

## Starting servers eagerly

By default, Heddle starts each server the first time you open one of its
files. That keeps an editor from starting every container's server when you
only open one file. However, until then, Heddle can't tell the client
about that server's features, and workspace symbol search and references don't
cover it.

`heddle --eager` (or `heddle serve --eager ruby-lsp`, naming
server types as usual) starts every server in the config as soon as the client
connects, and waits up to 30 s for them before finishing its handshake. The
client then learns every feature and LSP command up front. Use it for agents,
and for clients that only use what a server announces at startup. A server that
takes longer joins when it's ready, as it would without the flag. A server
that fails to start is reported as usual, and starts again the next time you
open one of its files.

## Tracing messages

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
