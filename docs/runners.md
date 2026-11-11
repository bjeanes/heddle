# Runners

[Heddle](../README.md) is a language server that runs a repo's real language
servers behind it, wherever each one needs to run. By default, it runs a
server's command on your machine. To run it elsewhere, such as in a container,
the config names a runner for it.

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
  what it prints in [the cache](configuring.md#paths-and-fetched-files) for
  you to open. Each `read` has 10 s to finish.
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

Added to the [full example](configuring.md#server-types-and-scopes), this
starts a `ruby:3.3` container with the repo mounted at `/src`, then runs
`bundle exec ruby-lsp` in it from `/src/tools/cli`. Since
`docker run --detach` returns once the container has started, the container is
ready by the time `start` runs.

Heddle doesn't stop the container afterwards, though. When the backend exits,
the container keeps running until you `docker stop` it. Only then does `--rm`
remove it. [known-issues.md](known-issues.md#starting-stopping-and-failures)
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

## Example runners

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
  `compose`, which defaults to `["docker", "compose"]`. It's an ordinary value
  like `service`. Sharing the runner's name doesn't make it special.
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
