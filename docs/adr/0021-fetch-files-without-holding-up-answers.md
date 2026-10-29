# 0021. Fetch files without holding up answers

Status: Accepted, 2026-10-30. Amends
[0018](0018-cache-fetched-files-by-slot-outside-the-repo.md).

## Context

When a backend's answer refers to a file that only the backend can see, such
as a gem inside its container, heddle copies the file into its cache with the
runner's `read` command before it passes the answer on
([0007](0007-declare-paths-and-fetch-the-rest.md)). It ran one `read` at a
time. It also did this on the thread that reads the backend's messages. Until
it finished, heddle read nothing else from that backend. Since the cache
outlives a backend, and the file may have changed in the container since,
each new backend copied a file again the first time it needed it, even if the
cache had a copy ([0018](0018-cache-fetched-files-by-slot-outside-the-repo.md)).

In one trace, ruby-lsp answered a `textDocument/definition` in 18 ms with 324
locations, each in a different gem. The backend had just restarted. So, heddle
copied every one of those files again, whatever the cache held. It took
46.5 s to answer the client, about 143 ms per file. Every other answer from
that backend waited behind it. To the user, the editor hung. Each of the
choices below would have shortened that wait.

## Options considered

- **Where to handle a response.** On the read loop, as before, or on a thread
  of its own. LSP treats the responses to different requests as independent.
  The notifications from one backend are another matter. A client expects a
  backend's `$/progress` to begin before it ends, for example.
- **How to run threads.** Jolt has `future`, which runs its body on a thread of
  its own, and promises to wait on. Its agents are atoms that run each action
  straight away. It has no core.async or `Semaphore`. When I tried a fixed
  thread pool from `Executors`, the Jolt process didn't exit afterwards.
- **What to do with a copy the cache already has.** heddle could wait for a
  fresh copy, as before. It could answer with the cached copy and fetch a
  fresh one in the background. Or it could trust the cache and never fetch
  the file again. Since gem paths include their versions, a stale copy is
  unlikely. However, if the file did change, such as in a rebuilt image,
  trusting the cache would leave its copy wrong for good.
- **How many `read` execs to run at once.** One, as before, as many as there
  are files, or a small fixed number.

## Decision

heddle handles each response from a backend on a `future` of its own. Before
it starts the `future`, the read loop takes the request's callback from its
table. That way, if the backend stops straight after, heddle doesn't also
answer the request as one the backend stopped before answering. It still
handles the backend's notifications and requests on the read loop, in the
order the backend sent them. Since those may refer to fetched files too, as
diagnostics might, they still wait for their files.

When a backend first needs a file that the cache already has a copy of, heddle
answers with the copy straight away and fetches the file again in the
background. As before, the new copy is written beside the old one, then
renamed over it. A backend never runs two fetches of the same file at once. A
caller that needs a file with no copy yet waits for the fetch already under
way.

Each backend runs up to six `read` execs at once, through a small pool built
on `future`. Since a pool from `Executors` kept the Jolt process from exiting,
this pool's threads end once the work runs out. Reads of files with no copy go
before refreshes, since an answer is waiting for them.

I picked six as a small number that bounds how many `read` execs reach a
runner at once. I didn't measure it. One at a time is what took 46.5 s. One
exec per file with no cap could swamp a runner, such as with 324
`docker compose exec`s at once. Six is a constant, as the timeouts are.

## Consequences

One slow answer no longer holds up a backend's other answers. If an answer
refers only to files in the cache, heddle sends it without waiting for any
`read`. A cold cache still costs a `read` per file.

I measured both cases in a later trace from VS Code. An answer that referred
to the same 324 files, all in the cache, reached the client 96 ms after
ruby-lsp sent it. Other answers from ruby-lsp reached the client within 1-2 ms
of it sending them. One answer that referred to about 165 files, about 161 of
them with no copy, took 3.9 s. That is about 145 ms per `read` if six ran at
once, close to the 143 ms each took one at a time. So, the numbers fit six
reads running at once, each as slow as before. Since the trace records only
LSP messages, I couldn't confirm how far the reads overlapped.

The client may now get a backend's answers in a different order from the one
the backend sent them in, which LSP allows. A notification that refers to
files with no copy still holds up the backend's later notifications while
they are fetched. Until a refresh finishes, the editor may open a copy that is
out of date. If a refresh fails, heddle logs it and keeps the old copy, since
no answer is waiting to report it in. If a runner can't cope with six `read`
execs at once, we can make the number configurable.
