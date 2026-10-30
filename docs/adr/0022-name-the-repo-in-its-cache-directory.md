# 0022. Name the repo in its cache directory

Status: Accepted, 2026-10-31

## Context

When a backend's answer refers to a file only it can see, such as a gem inside
its container, heddle copies the file into its cache
([0007](0007-declare-paths-and-fetch-the-rest.md),
[0018](0018-cache-fetched-files-by-slot-outside-the-repo.md)). The copy lives
at `<root>/heddle/<repo>-<crc>/<server type>/<scope>/=/<server path>`, outside
the repo.

The Neovim module ([0009](0009-ship-a-neovim-module.md)) found a buffer's repo
by looking for `.heddle.toml` in the directories above its file. Since a copy
has no config above it, heddle's client never attached to it after
go-to-definition led there. The module also let the user's own servers start
on it, as it would for any file outside a repo heddle serves. Navigating on
from the copy then failed, with Neovim saying no server attached to the buffer
supported `textDocument/definition`.

heddle itself already routed requests about a copy to the backend that
fetched it. It still had two gaps. Since it only looked among running
backends, nothing started if a copy was the first file opened. It also kept
the cache root's path as given. On macOS, the default root is under `/var`,
which is a symlink to `/private/var`. Since Neovim resolves symlinks in the
names of the files it opens, a copy's URI didn't fall under the cache root
heddle knew. Both are fixed alongside this record.

That leaves the module needing to work out, from a buffer's path alone, which
repo a copy belongs to. It has to do so before any client runs on the buffer,
since Neovim asks for a client's root before starting or reusing it. When
Neovim restarts with a copy open, no client is running at all.

## Options considered

- **Encode the repo's full path in the cache layout**, so that the module
  could read it back from the copy's path. The cache path already holds the
  server type, the scope and the copy's whole server path. Adding the repo's
  full path could run into limits on path length or depth on some file
  systems.
- **Announce the cache directory in the `initialize` result's `experimental`
  field.** That does nothing until a client runs, which rules out a copy
  opened first.
- **Match the buffer against the document selectors heddle registers.** Those
  already include each backend's cache. However, reading them means digging
  into a running client's registrations, which needs a running client too.
  With `--eager`, heddle doesn't register any selectors.
- **Work the repo out from the cache layout.** The repo's directory is its
  name and the CRC-32 of its path. The module would need a CRC-32 in Lua, and
  could only check candidate repos it already knew about. A hash can't be
  inverted to find the repo.
- **Write the repo's path to a file in its cache directory**, for the module
  to find above the copy.

## Decision

When heddle starts serving a repo, it writes the repo's path, followed by a
newline, to `.heddle-repo` in the repo's cache directory,
`<root>/heddle/<repo>-<crc>/`. It writes the file under a name of its own and
renames it into place, since other proxies on the repo may be reading it. It
only rewrites the file if it names another path. A file is the pragmatic
choice. It works before any client runs. It also doesn't make the cache's
paths any longer.

The module's `root(bufnr)` returns the directory with `.heddle.toml` above the
file. Failing that, it finds `.heddle-repo` in the nearest directory above
that has one, and returns the repo it names, with symlinks resolved, if that
repo has a `.heddle.toml`. The client's `root_dir` and the check that keeps
the user's servers out both use it. Since Neovim reuses a client with the same
name and root, a copy joins its repo's client. heddle then routes the copy to
the backend whose cache holds it, starting that backend if need be. See
[Paths] in DESIGN.md.

## Consequences

The file's name, place and contents are now a contract between heddle and the
module, and possibly other clients later. Changing any of them means changing
both sides together. A copy fetched by an older heddle has no marker until a
newer heddle serves its repo again.

heddle writes the file whenever it serves a repo, whether or not it fetches
anything. That leaves a small directory per repo in the cache root. A repo
whose config lives elsewhere, through `--config`, has no `.heddle.toml`. The
module leaves its copies alone, as it already leaves the repo's own files.

`test/nvim/fetched.lua` checks the whole path in Neovim, through the
`nvim-with-heddle` package. `nix flake check` runs it on every system the
flake supports.

[Paths]: ../../DESIGN.md#paths-1
