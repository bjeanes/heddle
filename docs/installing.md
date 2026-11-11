# Installing Heddle

[Installing it](../README.md#installing-it) in the README covers downloading
the `edge` binary. This covers the other ways to get Heddle.

## From a tagged release

There aren't any tagged releases yet. Once there are, each will name its
archives for the version, so you'll be able to write the link out yourself. For
a tag `vX.Y.Z`, the macOS archive will be at
`https://github.com/bjeanes/heddle/releases/download/vX.Y.Z/heddle-vX.Y.Z-darwin-arm64.tar.gz`.
For any release, you can also copy the archive's link from the release page and
run `curl -fL <link> | tar -xz heddle`. Naming `heddle` unpacks just the
binary. The archive also holds Heddle's licence and the notices for the
software it bundles.

## With Nix

With Nix, you can build Heddle from the flake instead, on aarch64 macOS or on
aarch64 or x86_64 Linux. To run it without installing it, use
`nix run github:bjeanes/heddle`, or `nix run .#heddle` from a checkout. Put
Heddle's arguments after `--`, as in `nix run github:bjeanes/heddle -- help`.
To install it from your own flake, add
`inputs.heddle.url = "github:bjeanes/heddle";` to its inputs. Then add
`heddle.packages.${pkgs.stdenv.hostPlatform.system}.heddle` to your packages,
such as `home.packages` with home-manager.

To build it from a checkout and install it in one go, run
`nix profile install .#heddle` from the repo root. That adds it to your Nix
profile as `heddle`. After you pull new changes, `nix profile upgrade heddle`
rebuilds it from the checkout as it stands then.
