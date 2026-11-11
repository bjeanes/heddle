# Contributing

[DESIGN.md](DESIGN.md) covers how Heddle works.
[docs/adr](docs/adr/README.md) records the decisions behind it, and what else
was considered.

## Building it

To build it yourself, you need Nix with flakes. The dev shell provides Jolt,
for aarch64 macOS and for aarch64 and x86_64 Linux.

```sh
nix develop
jolt build -m heddle.main -o out/heddle
```

That writes a single binary to `out/heddle`. Put it on your `PATH`,
or point your editor at it directly.

To install it from a checkout with `nix profile`, see
[docs/installing.md](docs/installing.md#with-nix).

## Testing

In the dev shell, `jolt -M:test` runs the test suite.

To check the whole Neovim setup against the monorepo example, bring up its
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
