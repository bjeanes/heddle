# Claude Code

[Heddle](../README.md) is a language server that runs a repo's real language
servers behind it, wherever each one needs to run. Its Claude Code plugin puts
Heddle behind Claude's `LSP` tool.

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

## Enabling it only where you need it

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

For a repo whose config
[lives elsewhere](configuring.md#using-a-config-from-elsewhere), try setting
`HEDDLE_CONFIG` in the environment you start Claude Code from, as in
`HEDDLE_CONFIG=~/configs/shop.toml claude`. I expect Heddle to inherit it from
Claude Code, but I haven't confirmed that.

Because of `--eager`, workspace symbol search covers every service from the
start. However, Heddle waits up to 30 s for the backends before it answers
`initialize`. Until then, Claude Code reports that Heddle is starting.

## Letting Claude open cached files

Claude Code drops go-to-definition results that point into a git-ignored
directory. I confirmed from a [trace](cli.md#tracing-messages) that Heddle had
returned the location. Hover still showed it as a link. Since a cache in the
repo has to be ignored, Claude can only follow a server into an installed gem
when [the cache](configuring.md#paths-and-fetched-files) is outside the repo.
`xdg = true` keeps it in `~/.cache/heddle`:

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
