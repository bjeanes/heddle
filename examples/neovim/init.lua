-- The init.lua that the flake's nvim-with-heddle package runs, once it has put
-- heddle's plugin on the runtimepath. Since that is all the config Neovim needs
-- to use heddle, this also serves as a minimal example of one.

require('heddle').setup()
vim.diagnostic.config({ virtual_text = true })
if vim.fn.argc() == 1 and vim.fn.isdirectory(vim.fn.argv(0)) == 1 then
  vim.cmd.cd(vim.fn.argv(0))
end
