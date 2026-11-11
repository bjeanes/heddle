# Neovim

[Heddle](../README.md) is a language server that runs a repo's real language
servers behind it, wherever each one needs to run. Its Neovim module sets
Heddle up in Neovim, and keeps your usual servers out of its way.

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
[lives elsewhere](configuring.md#using-a-config-from-elsewhere). For one of
those, write the Neovim LSP config for Heddle yourself, with `root_markers`
that fit the repo and `--config` in `cmd`.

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
[`lua/heddle.lua`](../lua/heddle.lua) to run LSP commands.

Heddle logs to stderr, which Neovim writes to its LSP log
(`:lua vim.cmd.edit(vim.lsp.log.get_filename())`).

## Trying it on an example

To try an example in Neovim without changing your own setup, run these from
the root of a checkout. They bring up the example's containers, then open it
with the flake's `nvim-with-heddle` package:

```sh
docker compose --project-directory examples/monorepo up --detach
nix run .#nvim-with-heddle -- examples/monorepo
```

That opens Neovim in the example's directory, with Heddle's plugin set up and
none of your own config or plugins. Its config,
[`examples/neovim/init.lua`](../examples/neovim/init.lua), shows how little
Neovim needs to use Heddle. Open a Ruby file, such as
`services/api/lib/greeting.rb`, to start Heddle. This Neovim keeps its
history and logs apart from your usual Neovim's, in directories such as
`~/.local/state/nvim-with-heddle`.

## Installing the module with Nix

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
