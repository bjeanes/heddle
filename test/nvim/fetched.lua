-- This Source Code Form is subject to the terms of the Mozilla Public
-- License, v. 2.0. If a copy of the MPL was not distributed with this
-- file, You can obtain one at https://mozilla.org/MPL/2.0/.

-- Checks that Neovim, set up as the nvim-with-heddle package sets it up, keeps
-- using heddle in the copies of files that heddle fetched from a backend. The
-- backend is fake-backend.lua, run by this Neovim's own binary, and its "gems"
-- are files on the host outside the repo. Run it with the package:
--
--   nvim-with-heddle --headless -l test/nvim/fetched.lua
--
-- It exits non-zero if any check fails.

local here = vim.fs.dirname(vim.fn.fnamemodify(arg[0], ':p'))
local work = vim.fn.tempname()
local repo, gems = work .. '/repo', work .. '/gems'
local cache, cache_link = work .. '/cache', work .. '/cache-link'
vim.fn.mkdir(repo .. '/lib', 'p')
vim.fn.mkdir(gems, 'p')
vim.fn.mkdir(cache, 'p')
vim.uv.fs_symlink(cache, cache_link)
vim.fn.writefile({ 'A' }, repo .. '/lib/a.rb')
vim.fn.writefile({ 'module First; end' }, gems .. '/first.rb')
vim.fn.writefile({ 'module Second; end' }, gems .. '/second.rb')
vim.fn.writefile({
  ("cache = { path = '%s' }"):format(cache_link),
  '[servers.fake]',
  "languages = ['ruby']",
  "[scopes.'.']",
  ("fake = { runner = 'local', command = ['%s', '--clean', '--headless', '-l', '%s', '%s'], paths = { '.' = '/srv' } }"):format(
    vim.v.progpath,
    here .. '/fake-backend.lua',
    gems
  ),
  '[runners.local]',
  "start = ['{cfg:command}']",
  "read = ['cat', '{read:file}']",
}, repo .. '/.heddle.toml')

-- A stand-in for the user's own Ruby server, which has to stay out of heddle's
-- files, fetched copies included.
vim.lsp.config('ruby_lsp', {
  cmd = function(dispatchers)
    return {
      request = function(method, _, callback)
        callback(nil, method == 'initialize' and { capabilities = {} } or nil)
        return true, 1
      end,
      notify = function(method)
        if method == 'exit' then
          dispatchers.on_exit(0, 15)
        end
      end,
      is_closing = function()
        return false
      end,
      terminate = function() end,
    }
  end,
  filetypes = { 'ruby' },
})
vim.lsp.enable('ruby_lsp')

local failures = 0

local function check(ok, what, detail)
  print(('%s %s%s'):format(ok and 'ok  ' or 'FAIL', what, detail and (': ' .. detail) or ''))
  if not ok then
    failures = failures + 1
  end
  return ok
end

local function names(bufnr)
  return table.concat(
    vim.tbl_map(function(c)
      return c.name
    end, vim.lsp.get_clients({ bufnr = bufnr })),
    ', '
  )
end

local function heddle_ready(bufnr)
  return vim.wait(20000, function()
    local client = vim.lsp.get_clients({ bufnr = bufnr, name = 'heddle' })[1]
    return client and client.initialized and client:supports_method('textDocument/definition', bufnr)
  end, 50)
end

-- Checks that heddle, and only heddle, serves the buffer.
local function check_served(bufnr)
  check(heddle_ready(bufnr), 'heddle attached and offers definition')
  check(names(bufnr) == 'heddle', 'no other client attached', names(bufnr))
end

local function jump()
  local before = vim.api.nvim_get_current_buf()
  vim.lsp.buf.definition()
  vim.wait(20000, function()
    return vim.api.nvim_get_current_buf() ~= before
  end, 50)
  return vim.api.nvim_get_current_buf()
end

local function in_cache(bufnr, file)
  local name = vim.api.nvim_buf_get_name(bufnr)
  return vim.startswith(name, vim.uv.fs_realpath(cache) .. '/heddle/') and vim.endswith(name, file), name
end

print('a file in the repo')
vim.cmd.edit(repo .. '/lib/a.rb')
local in_repo = vim.api.nvim_get_current_buf()
check_served(in_repo)

print('\njumping into a fetched copy')
local first = jump()
check(in_cache(first, '/first.rb'))
check(vim.bo[first].readonly, 'read-only')
check_served(first)

print('\njumping on into another fetched copy')
local second = jump()
check(in_cache(second, '/second.rb'))
check_served(second)

print('\njumping back into the repo')
check(jump() == in_repo, 'back in ' .. vim.api.nvim_buf_get_name(in_repo), vim.api.nvim_buf_get_name(0))

print('\nopening a fetched copy through the symlink, with no client running')
local copy = vim.api.nvim_buf_get_name(first)
for _, client in ipairs(vim.lsp.get_clients()) do
  client:stop()
end
check(
  vim.wait(10000, function()
    return #vim.lsp.get_clients() == 0
  end, 50),
  'every client stopped'
)
vim.cmd('silent %bwipeout!')
vim.cmd.edit(cache_link .. copy:sub(#vim.uv.fs_realpath(cache) + 1))
local cold = vim.api.nvim_get_current_buf()
check(vim.api.nvim_buf_get_name(cold) == copy, 'Neovim resolved the symlink', vim.api.nvim_buf_get_name(cold))
check_served(cold)
check(in_cache(jump(), '/second.rb'))

for _, client in ipairs(vim.lsp.get_clients()) do
  client:stop()
end
vim.wait(10000, function()
  return #vim.lsp.get_clients() == 0
end, 50)
print(('\n%s'):format(failures == 0 and 'all checks passed' or (failures .. ' check(s) failed')))
os.exit(failures == 0 and 0 or 1)
