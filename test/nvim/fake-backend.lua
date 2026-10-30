-- This Source Code Form is subject to the terms of the Mozilla Public
-- License, v. 2.0. If a copy of the MPL was not distributed with this
-- file, You can obtain one at https://mozilla.org/MPL/2.0/.

-- A backend for fetched.lua, which sees the repo at /srv. Going to the
-- definition from a file in the repo leads to first.rb in GEMS-DIR, from there
-- to second.rb, and from there back to lib/a.rb in the repo.
--
--   nvim --clean --headless -l fake-backend.lua GEMS-DIR

local gems = arg[1]

local function read_message()
  local length
  while true do
    local line = io.stdin:read('*l')
    if not line then
      return nil
    end
    line = line:gsub('\r$', '')
    if line == '' then
      break
    end
    length = tonumber(line:match('^Content%-Length: (%d+)')) or length
  end
  return vim.json.decode(io.stdin:read(length))
end

local function send(msg)
  msg.jsonrpc = '2.0'
  local body = vim.json.encode(msg)
  io.stdout:write(('Content-Length: %d\r\n\r\n%s'):format(#body, body))
  io.stdout:flush()
end

local function location(path)
  local start = { line = 0, character = 0 }
  return { uri = vim.uri_from_fname(path), range = { start = start, ['end'] = start } }
end

local definitions = {
  [vim.uri_from_fname(gems .. '/first.rb')] = gems .. '/second.rb',
  [vim.uri_from_fname(gems .. '/second.rb')] = '/srv/lib/a.rb',
}

while true do
  local msg = read_message()
  if not msg or msg.method == 'exit' then
    break
  end
  if msg.id and msg.method then
    local result = vim.NIL
    if msg.method == 'initialize' then
      result = { capabilities = { textDocumentSync = 1, definitionProvider = true } }
    elseif msg.method == 'textDocument/definition' then
      result = { location(definitions[msg.params.textDocument.uri] or (gems .. '/first.rb')) }
    end
    send({ id = msg.id, result = result })
  end
end
