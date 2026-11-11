# Editors and agents

[Heddle](../README.md) is a language server that runs a repo's real language
servers behind it, wherever each one needs to run. To an editor or agent, it's
one ordinary language server.

Neovim and Claude Code have guides of their own, in [neovim.md](neovim.md) and
[claude-code.md](claude-code.md). This covers everything else.

## Any editor

Any editor that can run a language server as a command, over its stdin and
stdout, can run Heddle. Configure Heddle in it as a single language server:

- The command is `heddle`, or `heddle --eager` for an editor that only uses
  what a server announces at startup (see
  [Starting servers eagerly](cli.md#starting-servers-eagerly)).
- Its languages are the ones `heddle languages` prints for the repo. A server
  type that matches files only by `globs` adds none to that list. Add the
  language IDs of those files yourself.
- The workspace is the repo root. Heddle looks for `.heddle.toml` in the
  workspace roots the editor names, then in the working directory the editor
  started Heddle in. It doesn't look in parent directories.

Then turn off the editor's usual servers for those languages, in that repo.
Otherwise, the editor starts them as well, on your machine, for the same files.
You'd then get answers from both, such as two sets of diagnostics. The
[Neovim module](neovim.md) does this for you. In Claude Code, you turn the other
plugins off, as
[Enabling it only where you need it](claude-code.md#enabling-it-only-where-you-need-it)
describes.

## VS Code

VS Code doesn't have a built-in way to run a language server as a command. The
third-party [Simple LSP Client][1] extension can. It's one of several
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

## Agents, through an MCP bridge

For Claude Code, use [the plugin](claude-code.md) instead. Adding Heddle itself
as an MCP server, as in `claude mcp add heddle -- heddle serve`, doesn't work.
MCP is a different protocol from the LSP that Heddle speaks. When I tried it,
Claude Code gave up waiting after 30 s.

For other agents, bridges such as [mcp-language-server][2] give an agent a
language server's tools over MCP. Give it the bare command, which serves every
server type in the config, with `--eager`, and the repo root as the workspace:

```sh
mcp-language-server --workspace /path/to/repo --lsp heddle -- --eager
```

Without `--eager`, workspace symbol search and references across services
find nothing until the agent opens a file in each service.

I haven't tried this with a bridge yet.

[1]: https://marketplace.visualstudio.com/items?itemName=wdomitrz.simple-lsp-client
[2]: https://github.com/isaacphi/mcp-language-server
