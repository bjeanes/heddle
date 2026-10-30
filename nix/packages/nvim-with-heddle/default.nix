# This Source Code Form is subject to the terms of the Mozilla Public
# License, v. 2.0. If a copy of the MPL was not distributed with this
# file, You can obtain one at https://mozilla.org/MPL/2.0/.

{
  lib,
  writeText,
  writeShellApplication,
  neovim-unwrapped,
  vim-plugin,
}:

let
  init = writeText "init.lua" (
    ''
      vim.opt.runtimepath:prepend('${vim-plugin}')
    ''
    + builtins.readFile ../../../examples/neovim/init.lua
  );
in
writeShellApplication {
  name = "nvim-with-heddle";
  text = ''
    export NVIM_APPNAME=nvim-with-heddle
    exec ${lib.getExe neovim-unwrapped} -u ${init} "$@"
  '';
}
